/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "approveplugin.h"

#include <KPluginFactory>

#include <QDir>
#include <QLocalSocket>
#include <QStandardPaths>
#include <QUuid>

#include <sys/socket.h>

#include "plugin_approve_debug.h"
#include <core/device.h>

K_PLUGIN_CLASS_WITH_JSON(ApprovePlugin, "kdeconnect_approve.json")

static const int MAX_SESSIONS = 8;

ApprovePlugin::ApprovePlugin(QObject *parent, const QVariantList &args)
    : KdeConnectPlugin(parent, args)
{
    // One socket per device. It exists only while the phone is connected, so the
    // helper can tell right away whether this route is worth trying.
    QDir dir(QStandardPaths::writableLocation(QStandardPaths::RuntimeLocation));
    dir.mkpath(QStringLiteral("remote-it-up"));
    const QString path = dir.filePath(QStringLiteral("remote-it-up/") + device()->id());

    QLocalServer::removeServer(path);
    m_server.setSocketOptions(QLocalServer::UserAccessOption);
    connect(&m_server, &QLocalServer::newConnection, this, &ApprovePlugin::accept);
    if (!m_server.listen(path)) {
        qCWarning(KDECONNECT_PLUGIN_APPROVE) << "Could not listen on" << path << m_server.errorString();
    }
}

ApprovePlugin::~ApprovePlugin()
{
    m_server.close();
    for (const Session &session : std::as_const(m_sessions)) {
        session.socket->disconnect(this);
        session.socket->abort();
    }
}

void ApprovePlugin::accept()
{
    while (QLocalSocket *socket = m_server.nextPendingConnection()) {
        connect(socket, &QLocalSocket::disconnected, socket, &QObject::deleteLater);

        ucred peer{};
        socklen_t length = sizeof(peer);
        const bool known = getsockopt(socket->socketDescriptor(), SOL_SOCKET, SO_PEERCRED, &peer, &length) == 0;
        if (!known || peer.uid != 0 || m_sessions.size() >= MAX_SESSIONS) {
            socket->abort();
            socket->deleteLater();
            continue;
        }

        const QString id = QUuid::createUuid().toString(QUuid::WithoutBraces);
        m_sessions.insert(id, {socket});
        auto forward = [this, id, socket] {
            if (!send(id, m_sessions[id].sent++, socket->readAll(), false)) {
                m_sessions.remove(id);
                socket->abort();
            }
        };
        connect(socket, &QLocalSocket::readyRead, this, forward);
        connect(socket, &QLocalSocket::disconnected, this, [this, id] {
            // Absent if the phone was the one to close it
            if (m_sessions.contains(id)) {
                send(id, m_sessions.take(id).sent, {}, true);
            }
        });
        // Announces the session: the phone speaks first
        forward();
    }
}

bool ApprovePlugin::send(const QString &id, int number, const QByteArray &data, bool close)
{
    NetworkPacket np(PACKET_TYPE_APPROVE,
                     {
                         {QStringLiteral("session"), id},
                         {QStringLiteral("number"), number},
                         {QStringLiteral("data"), QString::fromLatin1(data.toBase64())},
                         {QStringLiteral("close"), close},
                     });
    return device()->sendPacketOnAllLinks(np);
}

void ApprovePlugin::receivePacket(const NetworkPacket &np)
{
    const QString id = np.get<QString>(QStringLiteral("session"));
    const auto session = m_sessions.find(id);
    if (session == m_sessions.end() || np.get<int>(QStringLiteral("number"), -1) != session->received) {
        return; // over, or a copy from another link
    }
    session->received++;
    QLocalSocket *socket = session->socket;
    const QByteArray data = QByteArray::fromBase64(np.get<QString>(QStringLiteral("data")).toLatin1());
    if (!data.isEmpty()) {
        socket->write(data);
    }
    if (np.get<bool>(QStringLiteral("close"), false)) {
        m_sessions.erase(session);
        socket->disconnectFromServer(); // after pending data is written
    }
}

#include "approveplugin.moc"
#include "moc_approveplugin.cpp"
