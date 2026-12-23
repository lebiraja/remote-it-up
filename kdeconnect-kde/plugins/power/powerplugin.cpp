/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "powerplugin.h"

#include <KPluginFactory>

#include <QDBusConnection>
#include <QDBusPendingCallWatcher>
#include <QDBusPendingReply>

#include "plugin_power_debug.h"
#include "poweraction.h"

K_PLUGIN_CLASS_WITH_JSON(PowerPlugin, "kdeconnect_power.json")

void PowerPlugin::receivePacket(const NetworkPacket &np)
{
    const QString action = np.get<QString>(QStringLiteral("action"));
    const QDBusMessage call = powerActionCall(action);
    if (call.type() == QDBusMessage::InvalidMessage) {
        qCWarning(KDECONNECT_PLUGIN_POWER) << "Unknown request" << action;
        return;
    }
    qCInfo(KDECONNECT_PLUGIN_POWER) << "The phone asked for" << action;
    auto watcher = new QDBusPendingCallWatcher(QDBusConnection::systemBus().asyncCall(call), this);
    connect(watcher, &QDBusPendingCallWatcher::finished, this, [this, watcher, action] {
        watcher->deleteLater();
        if (watcher->isError()) {
            qCWarning(KDECONNECT_PLUGIN_POWER) << action << "failed:" << watcher->error().message();
        }
        NetworkPacket reply(PACKET_TYPE_POWER, {{QStringLiteral("action"), action}, {QStringLiteral("done"), !watcher->isError()}});
        sendPacket(reply);
    });
}

#include "moc_powerplugin.cpp"
#include "powerplugin.moc"
