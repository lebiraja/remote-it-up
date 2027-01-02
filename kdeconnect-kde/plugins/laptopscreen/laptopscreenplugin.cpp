/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "laptopscreenplugin.h"

#include <KLocalizedString>
#include <KNotification>
#include <KPluginFactory>

#include <QCoreApplication>
#include <QDBusConnection>
#include <QDBusConnectionInterface>
#include <QDBusInterface>
#include <QDBusReply>
#include <QLocalSocket>
#include <QStandardPaths>
#include <QUdpSocket>

#include "plugin_laptopscreen_debug.h"
#include <core/backends/away/awaylinkprovider.h>
#include <core/device.h>
#include <core/kdeconnectconfig.h>

K_PLUGIN_CLASS_WITH_JSON(LaptopScreenPlugin, "kdeconnect_laptopscreen.json")

static const QString PACKET_TYPE_SCREEN = QStringLiteral("kdeconnect.remoteitup.screen");
static const QString PACKET_TYPE_SCREEN_REQUEST = QStringLiteral("kdeconnect.remoteitup.screen.request");
// Kept with the pairing, so that it goes when the pairing goes
static const QString KEY_PROPERTY = QStringLiteral("laptopScreenKey");
static const QString LOGIN1 = QStringLiteral("org.freedesktop.login1");
static constexpr int QUESTION_MS = 60000;

/** What is on while a phone is on the screen: the notification, and no idle lock */
class Company : public QObject
{
public:
    Company(const QString &phone, ScreenSession *session)
        : QObject(session)
        , m_screenSaver(QStringLiteral("org.freedesktop.ScreenSaver"), QStringLiteral("/ScreenSaver"), QStringLiteral("org.freedesktop.ScreenSaver"))
    {
        m_notification = new KNotification(QStringLiteral("laptopScreen"), KNotification::Persistent);
        m_notification->setComponentName(QStringLiteral("kdeconnect"));
        m_notification->setIconName(QStringLiteral("computer-laptop"));
        m_notification->setTitle(i18n("%1 is on this screen", phone));
        m_notification->setText(i18n("It sees and controls this laptop."));
        auto stop = m_notification->addAction(i18n("Stop"));
        QObject::connect(stop, &KNotificationAction::activated, session, [session] {
            session->end(QStringLiteral("stopped"));
        });
        m_notification->sendEvent();
        const QDBusReply<uint> reply = m_screenSaver.call(QStringLiteral("Inhibit"), QStringLiteral("Remote It Up"), i18n("%1 is on this screen", phone));
        m_cookie = reply.isValid() ? reply.value() : 0;
    }

    ~Company() override
    {
        if (m_notification) {
            m_notification->close();
        }
        if (m_cookie != 0) {
            m_screenSaver.asyncCall(QStringLiteral("UnInhibit"), m_cookie);
        }
    }

private:
    QPointer<KNotification> m_notification;
    QDBusInterface m_screenSaver;
    uint m_cookie = 0;
};

static bool isLocked()
{
    const QDBusInterface session(LOGIN1, QStringLiteral("/org/freedesktop/login1/session/auto"), LOGIN1 + QStringLiteral(".Session"), QDBusConnection::systemBus());
    return session.property("LockedHint").toBool();
}

static QString findServer()
{
    if (const QString other = qEnvironmentVariable("REMOTEITUP_SCREEN_SERVER"); !other.isEmpty()) {
        return other;
    }
    return QStandardPaths::findExecutable(QStringLiteral("gnome-remote-desktop-daemon"),
                                          {QStringLiteral("/usr/lib"), QStringLiteral("/usr/libexec"), QStringLiteral("/usr/lib/gnome-remote-desktop")});
}

LaptopScreenPlugin::LaptopScreenPlugin(QObject *parent, const QVariantList &args)
    : KdeConnectPlugin(parent, args)
{
    m_patience.setSingleShot(true);
    m_patience.setInterval(QUESTION_MS);
    connect(&m_patience, &QTimer::timeout, this, [this] {
        answer(false);
    });
    QDBusConnection bus = QDBusConnection::systemBus();
    bus.connect(LOGIN1,
                QString(),
                QStringLiteral("org.freedesktop.DBus.Properties"),
                QStringLiteral("PropertiesChanged"),
                this,
                SLOT(sessionPropertiesChanged(QString, QVariantMap)));
    bus.connect(LOGIN1,
                QStringLiteral("/org/freedesktop/login1"),
                LOGIN1 + QStringLiteral(".Manager"),
                QStringLiteral("PrepareForSleep"),
                this,
                SLOT(prepareForSleep(bool)));
    if (ScreenSession *session = mySession()) {
        adopt(session); // the phone was out of reach for a moment
    }
}

LaptopScreenPlugin::~LaptopScreenPlugin()
{
    if (m_question) {
        m_question->close();
    }
    if (ScreenSession *session = mySession()) {
        session->disconnect(this);
        // Null while the device itself is being deleted
        const auto parentDevice = qobject_cast<Device *>(parent());
        if (parentDevice && parentDevice->isPaired() && !parentDevice->isReachable()) {
            session->phoneAway();
        } else {
            session->end(QStringLiteral("stopped"));
        }
    }
}

ScreenSession *LaptopScreenPlugin::mySession() const
{
    ScreenSession *session = ScreenSession::current();
    return session && session->deviceId() == device()->id() ? session : nullptr;
}

bool LaptopScreenPlugin::active() const
{
    return mySession() != nullptr;
}

bool LaptopScreenPlugin::allowed() const
{
    return !KdeConnectConfig::instance().getDeviceProperty(device()->id(), KEY_PROPERTY).isEmpty();
}

void LaptopScreenPlugin::connected()
{
    if (ScreenSession *session = mySession()) {
        session->phoneBack();
    }
}

void LaptopScreenPlugin::receivePacket(const NetworkPacket &np)
{
    const QString action = np.get<QString>(QStringLiteral("action"));
    if (action == QLatin1String("start")) {
        ask(np);
    } else if (action == QLatin1String("sign")) {
        signIn(np);
    } else if (action == QLatin1String("reconnect")) {
        reconnect(np.get<QString>(QStringLiteral("session")));
    } else if (action == QLatin1String("stop")) {
        m_offeredKey.clear();
        takeQuestionBack();
        stop();
    } else if (action == QLatin1String("unlock")) {
        // Only rings the phone. Root's helper unlocks for a signed approval, see phonesudo/README.md
        m_unlocking.setRemainingTime(QUESTION_MS);
        auto socket = new QLocalSocket(this);
        connect(socket, &QLocalSocket::disconnected, socket, &QObject::deleteLater);
        connect(socket, &QLocalSocket::errorOccurred, socket, &QObject::deleteLater);
        socket->connectToServer(QStringLiteral("/run/phonesudo-return.sock"));
    }
}

bool LaptopScreenPlugin::findAddresses()
{
    m_phone = device()->getLocalIpAddress();
    if (m_phone.isNull()) {
        // Through the relay the phone arrives at loopback, from our own carrier. The gate still checks who it is.
        const auto away = AwayLinkProvider::instance();
        if (!away || !away->open() || !away->knows(device()->id())) {
            return false;
        }
        m_phone = m_local = QHostAddress(QHostAddress::LocalHost);
        return true;
    }
    // Connecting UDP sends nothing. It tells which of our addresses faces the phone.
    QUdpSocket probe;
    probe.connectToHost(m_phone, 9);
    probe.waitForConnected(500);
    m_local = probe.localAddress();
    bool isIPv4 = false;
    if (const quint32 ip = m_local.toIPv4Address(&isIPv4); isIPv4) {
        m_local = QHostAddress(ip);
    }
    return !m_local.isNull();
}

QString LaptopScreenPlugin::obstacle()
{
    if (!qEnvironmentVariable("XDG_CURRENT_DESKTOP").split(QLatin1Char(':')).contains(QLatin1String("GNOME"))) {
        return QStringLiteral("not-gnome");
    }
    if (findServer().isEmpty()) {
        return QStringLiteral("missing");
    }
    if (isLocked()) {
        return QStringLiteral("locked");
    }
    if (ScreenSession::current()) {
        return QStringLiteral("busy");
    }
    if (QDBusConnection::sessionBus().interface()->isServiceRegistered(QStringLiteral("org.gnome.RemoteDesktop.User"))) {
        return QStringLiteral("gnome-sharing");
    }
    if (const KdeConnectPlugin *mirror = device()->plugin(QStringLiteral("kdeconnect_mirror"));
        mirror && mirror->property("active").toStringList().contains(QLatin1String("screen"))) {
        return QStringLiteral("mirroring");
    }
    if (!findAddresses()) {
        return QStringLiteral("no-wifi");
    }
    return QString();
}

void LaptopScreenPlugin::sendEnd(const QString &reason)
{
    qCWarning(KDECONNECT_PLUGIN_LAPTOPSCREEN) << "No session for" << device()->name() << "-" << reason;
    NetworkPacket np(PACKET_TYPE_SCREEN, {{QStringLiteral("state"), QStringLiteral("ended")}, {QStringLiteral("reason"), reason}});
    sendPacket(np);
}

void LaptopScreenPlugin::ask(const NetworkPacket &np)
{
    takeQuestionBack(); // it was about the key of the last request
    if (ScreenSession *session = mySession()) {
        // It starts anew, so it does not know about the old one any more
        session->disconnect(this);
        session->end(QStringLiteral("stopped"));
        Q_EMIT activeChanged();
    }
    if (const QString code = obstacle(); !code.isEmpty()) {
        sendEnd(code);
        return;
    }
    m_offeredKey = QByteArray::fromBase64(np.get<QString>(QStringLiteral("key")).toLatin1());
    if (!PhoneAuth::isKey(m_offeredKey)) {
        m_offeredKey.clear();
        sendEnd(QStringLiteral("bad-signature"));
        return;
    }
    NetworkPacket answer(PACKET_TYPE_SCREEN,
                         {{QStringLiteral("state"), QStringLiteral("challenge")}, {QStringLiteral("challenge"), QString::fromLatin1(m_auth.newChallenge().toBase64())}});
    sendPacket(answer);
}

void LaptopScreenPlugin::signIn(const NetworkPacket &np)
{
    const QByteArray signature = QByteArray::fromBase64(np.get<QString>(QStringLiteral("signature")).toLatin1());
    if (m_question || m_offeredKey.isEmpty() || !m_auth.check(m_offeredKey, signature, KdeConnectConfig::instance().certificate(), device()->certificate())) {
        sendEnd(QStringLiteral("bad-signature"));
        return;
    }
    const QString known = KdeConnectConfig::instance().getDeviceProperty(device()->id(), KEY_PROPERTY);
    if (known.toLatin1() == m_offeredKey.toBase64()) {
        begin();
    } else {
        question();
    }
}

void LaptopScreenPlugin::takeQuestionBack()
{
    m_patience.stop();
    m_signedKey.clear();
    if (m_question) {
        m_question->disconnect(this);
        m_question->close();
        m_question.clear();
    }
}

void LaptopScreenPlugin::question()
{
    m_signedKey = m_offeredKey;
    m_question = new KNotification(QStringLiteral("laptopScreenAsk"), KNotification::Persistent);
    m_question->setComponentName(QStringLiteral("kdeconnect"));
    m_question->setIconName(QStringLiteral("computer-laptop"));
    m_question->setUrgency(KNotification::CriticalUrgency);
    m_question->setTitle(i18n("Let %1 see and control this laptop?", device()->name()));
    m_question->setText(i18n("This is asked only once. After that, one tap on that phone is enough while it is unlocked."));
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
    NetworkPacket np(PACKET_TYPE_SCREEN, {{QStringLiteral("state"), QStringLiteral("question")}});
    sendPacket(np);
}

void LaptopScreenPlugin::answer(bool allow)
{
    if (!m_patience.isActive() && !m_question) {
        return;
    }
    const QByteArray key = m_signedKey;
    takeQuestionBack();
    if (!allow || key.isEmpty()) {
        sendEnd(QStringLiteral("declined"));
        return;
    }
    KdeConnectConfig::instance().setDeviceProperty(device()->id(), KEY_PROPERTY, QString::fromLatin1(key.toBase64()));
    Q_EMIT activeChanged();
    if (const QString code = obstacle(); !code.isEmpty()) { // it may have been a minute
        sendEnd(code);
        return;
    }
    begin();
}

void LaptopScreenPlugin::begin()
{
    m_offeredKey.clear();
    if (const QString code = obstacle(); !code.isEmpty()) {
        sendEnd(code);
        return;
    }
    const QString name = QStringLiteral("remote-it-up-screen");
    QString helper = QStandardPaths::findExecutable(name, {QCoreApplication::applicationDirPath()});
    if (helper.isEmpty()) {
        helper = QStringLiteral(SCREEN_HELPER);
    }
    auto &config = KdeConnectConfig::instance();
    auto session = new ScreenSession(helper,
                                     {device()->id(), {findServer()}, config.certificate(), config.privateKey(), device()->certificate()},
                                     qApp);
    adopt(session);
    qCWarning(KDECONNECT_PLUGIN_LAPTOPSCREEN) << "Session for" << device()->name() << "starts";
    session->start(m_local, m_phone);
    Q_EMIT activeChanged();
}

void LaptopScreenPlugin::adopt(ScreenSession *session)
{
    connect(session, &ScreenSession::opened, this, [this, session](const ScreenSession::Door &door) {
        NetworkPacket np(PACKET_TYPE_SCREEN,
                         {{QStringLiteral("state"), QStringLiteral("open")},
                          {QStringLiteral("session"), session->id()},
                          {QStringLiteral("port"), door.port},
                          {QStringLiteral("user"), door.user},
                          {QStringLiteral("password"), door.password},
                          {QStringLiteral("fingerprint"), door.fingerprint}});
        sendPacket(np);
    });
    connect(session, &ScreenSession::liveChanged, this, [this, session](bool live) {
        // Stays through a short loss, so that it does not blink
        if (live && session->findChildren<QObject *>(QStringLiteral("company")).isEmpty()) {
            (new Company(device()->name(), session))->setObjectName(QStringLiteral("company"));
        }
    });
    connect(session, &ScreenSession::refused, this, [](const QString &why) {
        qCWarning(KDECONNECT_PLUGIN_LAPTOPSCREEN) << "Refused a connection:" << why;
    });
    connect(session, &ScreenSession::ended, this, [this](const QString &reason) {
        sendEnd(reason);
        Q_EMIT activeChanged();
    });
}

void LaptopScreenPlugin::reconnect(const QString &id)
{
    ScreenSession *session = mySession();
    if (!session || session->id() != id) {
        sendEnd(QStringLiteral("lost"));
    } else if (!findAddresses()) {
        session->phoneAway(); // Bluetooth is still there. Wi-Fi may come back.
    } else {
        session->reopen(m_local, m_phone);
    }
}

void LaptopScreenPlugin::stop()
{
    if (ScreenSession *session = mySession()) {
        session->end(QStringLiteral("stopped"));
    }
}

void LaptopScreenPlugin::forget()
{
    KdeConnectConfig::instance().setDeviceProperty(device()->id(), KEY_PROPERTY, QString());
    stop();
    Q_EMIT activeChanged();
}

void LaptopScreenPlugin::sessionPropertiesChanged(const QString &interface, const QVariantMap &properties)
{
    // Also comes for other people's sessions, so ask about this one
    if (interface != QLatin1String("org.freedesktop.login1.Session") || !properties.contains(QStringLiteral("LockedHint"))) {
        return;
    }
    const bool locked = isLocked();
    if (locked && mySession()) {
        mySession()->end(QStringLiteral("locked"));
    } else if (!locked && !m_unlocking.hasExpired()) {
        m_unlocking.setRemainingTime(0);
        NetworkPacket np(PACKET_TYPE_SCREEN, {{QStringLiteral("state"), QStringLiteral("unlocked")}});
        sendPacket(np);
    }
}

void LaptopScreenPlugin::prepareForSleep(bool start)
{
    if (start && mySession()) {
        mySession()->end(QStringLiteral("sleep"));
    }
}

QString LaptopScreenPlugin::dbusPath() const
{
    return QLatin1String("/modules/kdeconnect/devices/%1/laptopscreen").arg(device()->id());
}

#include "laptopscreenplugin.moc"
#include "moc_laptopscreenplugin.cpp"
