/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "screenrelay.h"

#include <QSslSocket>

#include <netinet/in.h>
#include <netinet/tcp.h>
#include <sys/socket.h>

static constexpr qint64 WAITING = 256 * 1024;

ScreenRelay::ScreenRelay(QSslSocket *phone, QTcpSocket *server, QObject *parent)
    : QObject(parent)
    , m_phone(phone)
    , m_server(server)
{
    m_phone->setParent(this);
    m_server->setParent(this);
    m_phone->setSocketOption(QAbstractSocket::LowDelayOption, 1);

    // The kernel notices a phone that vanished, while data waits for it and while it is quiet
    const int fd = m_phone->socketDescriptor();
    const auto set = [fd](int level, int option, int value) {
        ::setsockopt(fd, level, option, &value, sizeof(value));
    };
    set(SOL_SOCKET, SO_KEEPALIVE, 1);
    set(IPPROTO_TCP, TCP_KEEPIDLE, 5);
    set(IPPROTO_TCP, TCP_KEEPINTVL, 2);
    set(IPPROTO_TCP, TCP_KEEPCNT, 3);
    set(IPPROTO_TCP, TCP_USER_TIMEOUT, 10000);

    for (QTcpSocket *socket : {static_cast<QTcpSocket *>(m_phone), m_server}) {
        QTcpSocket *other = socket == m_server ? m_phone : m_server;
        socket->setReadBufferSize(WAITING);
        connect(socket, &QTcpSocket::readyRead, this, [this, socket, other] {
            pump(socket, other);
        });
        connect(socket, &QTcpSocket::disconnected, this, [this, socket, other] {
            if (m_over) {
                return;
            }
            pump(socket, other); // what came before the end
            m_over = true;
            other->disconnectFromHost();
            Q_EMIT ended();
        });
    }
    connect(m_phone, &QSslSocket::encryptedBytesWritten, this, [this] {
        pump(m_server, m_phone);
    });
    connect(m_server, &QTcpSocket::bytesWritten, this, [this] {
        pump(m_phone, m_server);
    });
    // Either side may have spoken, or left, before this was set up
    QMetaObject::invokeMethod(
        this,
        [this] {
            pump(m_phone, m_server);
            pump(m_server, m_phone);
            if (!m_over && (m_phone->state() != QAbstractSocket::ConnectedState || m_server->state() != QAbstractSocket::ConnectedState)) {
                m_over = true;
                Q_EMIT ended();
            }
        },
        Qt::QueuedConnection);
}

void ScreenRelay::pump(QTcpSocket *from, QTcpSocket *to)
{
    if (m_over) {
        return;
    }
    char buffer[16 * 1024];
    while (from->bytesAvailable() > 0 && to->bytesToWrite() + (to == m_phone ? m_phone->encryptedBytesToWrite() : 0) < WAITING) {
        const qint64 count = from->read(buffer, sizeof(buffer));
        if (count <= 0 || to->write(buffer, count) != count) {
            return;
        }
    }
}

#include "moc_screenrelay.cpp"
