/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QHash>
#include <QLocalServer>

#include <core/kdeconnectplugin.h>

#define PACKET_TYPE_APPROVE QStringLiteral("kdeconnect.remoteitup.approve")

class QLocalSocket;

/**
 * Carries fingerprint approvals for sudo and the lock screen to the phone.
 *
 * Root's `phonesudo` helper connects to a local socket, and its bytes are passed
 * to the phone and back unread. They are encrypted and signed end to end with
 * keys this process does not have, so it can drop an approval but not make one.
 */
class ApprovePlugin : public KdeConnectPlugin
{
    Q_OBJECT

public:
    explicit ApprovePlugin(QObject *parent, const QVariantList &args);
    ~ApprovePlugin() override;

    void receivePacket(const NetworkPacket &np) override;

private:
    struct Session {
        QLocalSocket *socket;
        int sent = 0;
        int received = 0;
    };

    void accept();
    /** Every packet goes over all links and is numbered, so that only the first copy counts */
    bool send(const QString &id, int number, const QByteArray &data, bool close);

    QLocalServer m_server;
    QHash<QString, Session> m_sessions;
};
