/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QDBusMessage>

/** The logind call for "lock", "sleep", "restart" or "shutdown". Nothing else has one, unlocking least of all. */
inline QDBusMessage powerActionCall(const QString &action)
{
    static const QString LOGIN1 = QStringLiteral("org.freedesktop.login1");
    if (action == QLatin1String("lock")) {
        return QDBusMessage::createMethodCall(LOGIN1,
                                              QStringLiteral("/org/freedesktop/login1/session/auto"),
                                              QStringLiteral("org.freedesktop.login1.Session"),
                                              QStringLiteral("Lock"));
    }
    const QString method = action == QLatin1String("sleep") ? QStringLiteral("Suspend")
        : action == QLatin1String("restart")                ? QStringLiteral("Reboot")
        : action == QLatin1String("shutdown")               ? QStringLiteral("PowerOff")
                                                            : QString();
    if (method.isEmpty()) {
        return {};
    }
    auto call = QDBusMessage::createMethodCall(LOGIN1, QStringLiteral("/org/freedesktop/login1"), QStringLiteral("org.freedesktop.login1.Manager"), method);
    call << false; // never open a password dialog on a laptop nobody is sitting at
    return call;
}
