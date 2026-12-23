/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QBluetoothAddress>
#include <QDBusMessage>
#include <QObject>
#include <QSet>
#include <QTimer>

#include "kdeconnectcore_export.h"

/**
 * Locks the session when a trusted phone goes out of Bluetooth range.
 *
 * Only a link that timed out counts. BlueZ reports a different reason when Bluetooth is
 * turned off on either side, the phone restarts, or this computer goes to sleep.
 */
class KDECONNECTCORE_EXPORT WalkAwayLock : public QObject
{
    Q_OBJECT

public:
    explicit WalkAwayLock(int graceMs, QObject *parent = nullptr);

    /** A trusted phone is connected. Also calls off a lock that is about to happen. */
    void phoneConnected(const QBluetoothAddress &address);

Q_SIGNALS:
    /** The screen locks after the grace period, unless the phone connects again. */
    void aboutToLock();

private Q_SLOTS:
    void deviceDisconnected(const QDBusMessage &signal);

private:
    void lock();

    QSet<QBluetoothAddress> m_phones;
    QTimer m_grace;
};
