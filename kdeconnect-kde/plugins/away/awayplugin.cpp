/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "awayplugin.h"

#include <KLocalizedString>
#include <KNotification>
#include <KPluginFactory>

#include <QFileInfo>
#include <QSysInfo>

#include <core/backends/away/awaylinkprovider.h>
#include <core/backends/away/laptopstate.h>
#include <core/device.h>
#include <core/kdeconnectconfig.h>
#include <core/phoneauth.h>

using namespace Qt::StringLiterals;

K_PLUGIN_CLASS_WITH_JSON(AwayPlugin, "kdeconnect_away.json")

static const QString PACKET_TYPE_AWAY = u"kdeconnect.remoteitup.away"_s;
static constexpr int QUESTION_MS = 60000;
static constexpr int MAX_REQUEST = 8192;

AwayPlugin::AwayPlugin(QObject *parent, const QVariantList &args)
    : KdeConnectPlugin(parent, args)
    , m_away(AwayLinkProvider::instance())
{
    m_patience.setSingleShot(true);
    m_patience.setInterval(QUESTION_MS);
    connect(&m_patience, &QTimer::timeout, this, [this] {
        answer(false);
    });
    if (m_away) {
        connect(m_away->laptop(), &LaptopState::changed, this, &AwayPlugin::sendState);
    }
}

AwayPlugin::~AwayPlugin()
{
    takeQuestionBack();
}

void AwayPlugin::connected()
{
    sendState();
}

void AwayPlugin::sendState()
{
    // Over the away link the provider does it
    if (m_away && !m_away->open() && m_away->knows(device()->id())) {
        NetworkPacket np = m_away->laptop()->packet();
        sendPacket(np);
    }
}

void AwayPlugin::receivePacket(const NetworkPacket &np)
{
    const QString action = np.get<QString>(u"action"_s);
    if (!m_away) {
        sendClosed(u"not-set-up"_s);
    } else if (action == "enroll"_L1) {
        enroll(np);
    } else if (action == "checks"_L1) {
        sendChecks();
    }
}

void AwayPlugin::enroll(const NetworkPacket &np)
{
    takeQuestionBack();
    m_key = QByteArray::fromBase64(np.get<QString>(u"key"_s).toLatin1());
    m_request = np.get<QString>(u"csr"_s).toLatin1();
    const bool fine = PhoneAuth::isKey(m_key) && m_request.size() <= MAX_REQUEST && m_request.startsWith("-----BEGIN CERTIFICATE REQUEST-----\n");
    if (m_away->host().isEmpty()) {
        sendClosed(u"not-set-up"_s);
    } else if (!fine) {
        sendClosed(u"bad-request"_s);
    } else if (m_away->knows(device()->id(), m_key)) {
        sendSetup(); // it only asks whether its certificate is there
    } else {
        m_question = new KNotification(u"awayAsk"_s, KNotification::Persistent);
        m_question->setComponentName(u"kdeconnect"_s);
        m_question->setIconName(u"network-connect"_s);
        m_question->setUrgency(KNotification::CriticalUrgency);
        m_question->setTitle(i18n("Let %1 reach this laptop from anywhere?", device()->name()));
        m_question->setText(i18n("It will need a fingerprint on that phone each time. You can switch Away off at any time."));
        connect(m_question->addAction(i18n("Allow")), &KNotificationAction::activated, this, [this] {
            answer(true);
        });
        connect(m_question->addAction(i18n("Do not allow")), &KNotificationAction::activated, this, [this] {
            answer(false);
        });
        connect(m_question, &KNotification::closed, this, [this] {
            if (m_patience.isActive()) {
                answer(false);
            }
        });
        m_question->sendEvent();
        m_patience.start();
        NetworkPacket question(PACKET_TYPE_AWAY, {{u"state"_s, u"question"_s}});
        sendPacket(question);
    }
}

void AwayPlugin::takeQuestionBack()
{
    m_patience.stop();
    if (m_question) {
        m_question->disconnect(this);
        m_question->close();
        m_question.clear();
    }
}

void AwayPlugin::answer(bool allow)
{
    if (!m_patience.isActive() && !m_question) {
        return;
    }
    takeQuestionBack();
    if (!allow) {
        sendClosed(u"declined"_s);
    } else if (m_away->accept(device()->id(), m_key, m_request)) {
        sendSetup();
        sendState();
    } else {
        sendClosed(u"failed"_s);
    }
}

void AwayPlugin::sendSetup()
{
    NetworkPacket np(PACKET_TYPE_AWAY,
                     {{u"state"_s, u"setup"_s}, {u"host"_s, m_away->host()}, {u"certificate"_s, QString::fromLatin1(m_away->phoneCertificate())}});
    sendPacket(np);
}

void AwayPlugin::sendClosed(const QString &reason)
{
    NetworkPacket np(PACKET_TYPE_AWAY, {{u"state"_s, u"closed"_s}, {u"reason"_s, reason}});
    sendPacket(np);
}

void AwayPlugin::sendChecks()
{
    // After a kernel update the old one's modules are gone, and a plugged in Wi-Fi or a reload of its driver fails
    const bool restart = !QFileInfo::exists(u"/usr/lib/modules/"_s + QSysInfo::kernelVersion());
    const QString screenKey = KdeConnectConfig::instance().getDeviceProperty(device()->id(), u"laptopScreenKey"_s);
    const LaptopState *laptop = m_away->laptop();
    QVariantList checks;
    const auto check = [&checks](const QString &id, bool ok) {
        checks.append(QVariantMap{{u"id"_s, id}, {u"ok"_s, ok}});
    };
    check(u"away-on"_s, m_away->enabled());
    check(u"seated"_s, m_away->state() == "waiting"_L1 || m_away->state() == "connected"_L1);
    check(u"charging"_s, laptop->charging());
    check(u"lid-open"_s, !laptop->lidClosed());
    check(u"no-restart-waiting"_s, !restart);
    check(u"screen-allowed"_s, !screenKey.isEmpty());
    NetworkPacket np(PACKET_TYPE_AWAY, {{u"state"_s, u"checks"_s}, {u"checks"_s, checks}});
    sendPacket(np);
}

#include "awayplugin.moc"
#include "moc_awayplugin.cpp"
