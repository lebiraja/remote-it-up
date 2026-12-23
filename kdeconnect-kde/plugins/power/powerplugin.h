/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <core/kdeconnectplugin.h>

#define PACKET_TYPE_POWER QStringLiteral("kdeconnect.remoteitup.power")
#define PACKET_TYPE_POWER_REQUEST QStringLiteral("kdeconnect.remoteitup.power.request")

/** Lets the phone lock, suspend, restart and shut down this computer, and tells it whether that worked. */
class PowerPlugin : public KdeConnectPlugin
{
    Q_OBJECT

public:
    using KdeConnectPlugin::KdeConnectPlugin;

    void receivePacket(const NetworkPacket &np) override;
};
