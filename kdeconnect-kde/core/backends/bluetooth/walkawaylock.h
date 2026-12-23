/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QBluetoothAddress>
#include <QDBusMessage>
#include <QElapsedTimer>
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

    /** The phone's absence locked the screen a short while ago, so it may well be on its way back. */
    bool isExpectingPhone() const;

Q_SIGNALS:
    /** The screen locks after the grace period, unless the phone connects again. */
    void aboutToLock();

    /** The phone whose absence locked the screen is here again. This unlocks nothing by itself. */
    void phoneReturned();

private Q_SLOTS:
    void deviceDisconnected(const QDBusMessage &signal);

private:
    void lock();

    QSet<QBluetoothAddress> m_phones;
    QTimer m_grace;
    QBluetoothAddress m_leaving;
    QBluetoothAddress m_lockedBy; // null unless this class locked the screen
    QElapsedTimer m_sinceLock;
};
