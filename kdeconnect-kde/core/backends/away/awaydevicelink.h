/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QLocalSocket>
#include <QQueue>

#include "backends/devicelink.h"

class AwayLinkProvider;

/**
 * The phone on another network, after its fingerprint was accepted. Every packet passes AwayRules here,
 * in both directions. Payloads keep their own TLS and travel as streams beside this one.
 */
class KDECONNECTCORE_EXPORT AwayDeviceLink : public DeviceLink
{
    Q_OBJECT

public:
    AwayDeviceLink(const DeviceInfo &deviceInfo, AwayLinkProvider *parent, QLocalSocket *socket);

    bool sendPacket(NetworkPacket &np) override;

    DeviceInfo deviceInfo() const override
    {
        return m_deviceInfo;
    }

    QString address() const override
    {
        return QString();
    }

private:
    void read();
    void deliver();

    AwayLinkProvider *m_provider;
    QLocalSocket *m_socket;
    DeviceInfo m_deviceInfo;

    struct Arrived {
        NetworkPacket packet;
        bool ready;
    };
    QQueue<std::shared_ptr<Arrived>> m_arrived; // in order, also if a payload takes a moment to connect
};
