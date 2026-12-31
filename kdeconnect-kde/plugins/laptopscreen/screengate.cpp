/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "screengate.h"

#include <QSslConfiguration>
#include <QSslSocket>

#include <unistd.h>

static constexpr int HANDSHAKE_MS = 5000;

ScreenGate::ScreenGate(const QSslCertificate &laptop, const QSslKey &key, const QSslCertificate &phone, QObject *parent)
    : QTcpServer(parent)
    , m_laptop(laptop)
    , m_key(key)
    , m_phone(phone)
{
    m_wait.setSingleShot(true);
    connect(&m_wait, &QTimer::timeout, this, [this] {
        shut();
        Q_EMIT gaveUp();
    });
}

/** The same address can come with or without the network interface, and as IPv4 inside IPv6. */
static QHostAddress plain(QHostAddress address)
{
    bool isIPv4 = false;
    const quint32 ip = address.toIPv4Address(&isIPv4);
    if (isIPv4) {
        return QHostAddress(ip);
    }
    address.setScopeId(QString());
    return address;
}

bool ScreenGate::open(const QHostAddress &local, const QHostAddress &phone, int waitMs)
{
    shut();
    m_failed = 0;
    m_address = plain(phone);
    if (m_phone.isNull() || local.isNull() || m_address.isNull()) {
        return false;
    }
    for (quint16 port = FIRST_PORT; port <= LAST_PORT; port++) {
        if (listen(local, port)) {
            m_wait.start(waitMs);
            return true;
        }
    }
    return false;
}

void ScreenGate::shut()
{
    close();
    m_wait.stop();
    const auto talking = std::exchange(m_talking, {});
    for (QSslSocket *socket : talking) {
        socket->disconnect(this);
        socket->abort();
        socket->deleteLater();
    }
}

void ScreenGate::refuse(QSslSocket *socket, const QString &why)
{
    if (!m_talking.removeOne(socket)) {
        return;
    }
    socket->disconnect(this);
    socket->abort();
    socket->deleteLater();
    const bool enough = ++m_failed >= TRIES;
    if (enough) {
        shut();
    }
    Q_EMIT refused(why);
    if (enough) {
        Q_EMIT gaveUp();
    }
}

void ScreenGate::incomingConnection(qintptr descriptor)
{
    auto socket = new QSslSocket(this);
    if (!socket->setSocketDescriptor(descriptor)) {
        ::close(descriptor);
        delete socket;
        return;
    }
    // Does not count as a try, or anyone on the Wi-Fi could shut the phone out
    if (plain(socket->peerAddress()) != m_address || m_talking.size() >= TRIES) {
        socket->abort();
        socket->deleteLater();
        Q_EMIT refused(QStringLiteral("not the phone's address"));
        return;
    }
    m_talking.append(socket);

    QSslConfiguration tls;
    tls.setProtocol(QSsl::TlsV1_3OrLater);
    tls.setLocalCertificate(m_laptop);
    tls.setPrivateKey(m_key);
    tls.setCaCertificates({m_phone});
    tls.setPeerVerifyMode(QSslSocket::VerifyPeer);
    tls.setSslOption(QSsl::SslOptionDisableSessionTickets, true);
    tls.setSslOption(QSsl::SslOptionDisableSessionSharing, true);
    socket->setSslConfiguration(tls);

    connect(socket, &QSslSocket::sslErrors, this, [this, socket] {
        // Paired certificates are self-signed, so what counts is that it is exactly the phone's
        if (socket->peerCertificate() == m_phone) {
            socket->ignoreSslErrors();
        }
    });
    connect(socket, &QSslSocket::encrypted, this, [this, socket] {
        if (socket->peerCertificate() != m_phone || socket->sessionProtocol() < QSsl::TlsV1_3) {
            refuse(socket, QStringLiteral("not the paired phone"));
            return;
        }
        m_talking.removeOne(socket);
        socket->disconnect(this);
        socket->setParent(nullptr);
        shut();
        Q_EMIT entered(socket);
    });
    connect(socket, &QSslSocket::disconnected, this, [this, socket] {
        refuse(socket, QStringLiteral("no valid certificate"));
    });
    connect(socket, &QSslSocket::errorOccurred, this, [this, socket] {
        refuse(socket, QStringLiteral("no valid certificate"));
    });
    QTimer::singleShot(HANDSHAKE_MS, socket, [this, socket] {
        refuse(socket, QStringLiteral("too slow")); // does nothing once it is in
    });
    socket->startServerEncryption();
}

#include "moc_screengate.cpp"
