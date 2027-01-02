/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "awaydoor.h"

#include "core_debug.h"
#include "kdeconnectconfig.h"

using namespace Qt::StringLiterals;

static constexpr int MAX_LINE = 64 * 1024;
static constexpr int MAX_WRONG = 3;
static constexpr int GREETING_MS = 15000;
// The phone asks for the finger itself, and hangs up by itself. This is for one that does neither.
static constexpr int OPENING_MS = 5 * 60000;

AwayDoor::AwayDoor(QLocalSocket *socket, const DeviceInfo &phone, const QByteArray &key, bool returning, QObject *parent)
    : QObject(parent)
    , m_socket(socket)
    , m_phone(phone)
    , m_key(key)
    , m_returning(returning)
{
    socket->setParent(this);
    connect(socket, &QLocalSocket::disconnected, this, &AwayDoor::failed);
    connect(socket, &QLocalSocket::readyRead, this, &AwayDoor::read);
    m_patience.setSingleShot(true);
    connect(&m_patience, &QTimer::timeout, this, &AwayDoor::failed);
    m_patience.start(GREETING_MS);

    NetworkPacket own = KdeConnectConfig::instance().deviceInfo().toIdentityPacket();
    tell(own);
    QMetaObject::invokeMethod(this, &AwayDoor::read, Qt::QueuedConnection);
}

void AwayDoor::tell(NetworkPacket &np)
{
    if (m_socket) {
        m_socket->write(np.serialize());
    }
}

QLocalSocket *AwayDoor::takeSocket()
{
    m_socket->disconnect(this);
    return std::exchange(m_socket, nullptr);
}

void AwayDoor::answer(const QString &state, const QVariantMap &more)
{
    NetworkPacket np(u"kdeconnect.remoteitup.away"_s, more);
    np.set(u"state"_s, state);
    tell(np);
}

void AwayDoor::read()
{
    while (m_socket && m_socket->canReadLine()) {
        NetworkPacket np;
        if (NetworkPacket::unserialize(m_socket->readLine(), &np)) {
            handle(np);
        }
    }
    if (m_socket && m_socket->bytesAvailable() > MAX_LINE) {
        Q_EMIT failed();
    }
}

void AwayDoor::handle(const NetworkPacket &np)
{
    if (!m_greeted) {
        NetworkPacket identity = np;
        if (!DeviceInfo::isValidIdentityPacket(&identity) || np.get<QString>(u"deviceId"_s) != m_phone.id) {
            Q_EMIT failed();
            return;
        }
        m_greeted = true;
        m_phone = DeviceInfo::FromIdentityPacketAndCert(np, m_phone.certificate);
        m_patience.start(OPENING_MS);
        // It says so only if its line broke. A call that Lebi starts anew needs a finger, even if the last goodbye got lost.
        if (m_returning && !np.get<bool>(u"returning"_s, false)) {
            m_returning = false;
            Q_EMIT startsAnew();
        }
        if (m_returning) {
            answer(u"open"_s);
            Q_EMIT opened(m_phone);
        } else {
            answer(u"locked"_s);
        }
        return;
    }
    if (np.type() != "kdeconnect.remoteitup.away.request"_L1) {
        return; // it knows that nothing else is possible yet
    }
    const QString action = np.get<QString>(u"action"_s);
    if (action == "challenge"_L1) {
        answer(u"challenge"_s, {{u"challenge"_s, QString::fromLatin1(m_auth.newChallenge().toBase64())}});
    } else if (action == "sign"_L1) {
        const QByteArray signature = QByteArray::fromBase64(np.get<QString>(u"signature"_s).toLatin1());
        if (m_auth.check(m_key, signature, KdeConnectConfig::instance().certificate(), m_phone.certificate)) {
            answer(u"open"_s);
            Q_EMIT opened(m_phone);
            return;
        }
        qCWarning(KDECONNECT_CORE) << "Away: a wrong signature from the paired phone";
        answer(u"closed"_s, {{u"reason"_s, u"bad-signature"_s}});
        if (++m_wrong >= MAX_WRONG) {
            Q_EMIT failed();
        }
    }
}

#include "moc_awaydoor.cpp"
