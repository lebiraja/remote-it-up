/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "walkawaylock.h"

#include <QDBusConnection>
#include <QDBusPendingCallWatcher>
#include <QDBusPendingReply>

#include "core_debug.h"

static const qint64 EXPECT_PHONE_MS = 30 * 60 * 1000;
static const QString LOGIN1 = QStringLiteral("org.freedesktop.login1");
static const QString SESSION_PATH = QStringLiteral("/org/freedesktop/login1/session/auto");
static const QString SESSION = QStringLiteral("org.freedesktop.login1.Session");

WalkAwayLock::WalkAwayLock(int graceMs, QObject *parent)
    : QObject(parent)
{
    m_grace.setSingleShot(true);
    m_grace.setInterval(graceMs);
    connect(&m_grace, &QTimer::timeout, this, &WalkAwayLock::lock);

    QDBusConnection::systemBus().connect(QStringLiteral("org.bluez"),
                                         QString(), // any device
                                         QStringLiteral("org.bluez.Device1"),
                                         QStringLiteral("Disconnected"),
                                         this,
                                         SLOT(deviceDisconnected(QDBusMessage)));
}

void WalkAwayLock::phoneConnected(const QBluetoothAddress &address)
{
    m_phones.insert(address);
    if (m_grace.isActive()) {
        qCInfo(KDECONNECT_CORE) << "Phone is back, not locking";
        m_grace.stop();
    }
    if (address == m_lockedBy) {
        qCInfo(KDECONNECT_CORE) << "Phone is back after the lock";
        m_lockedBy = QBluetoothAddress();
        Q_EMIT phoneReturned();
    }
}

bool WalkAwayLock::isExpectingPhone() const
{
    return !m_lockedBy.isNull() && m_sinceLock.elapsed() < EXPECT_PHONE_MS;
}

void WalkAwayLock::deviceDisconnected(const QDBusMessage &signal)
{
    // The path ends in eg: dev_00_11_22_33_44_55
    const QBluetoothAddress address(signal.path().section(QStringLiteral("/dev_"), -1).replace(QLatin1Char('_'), QLatin1Char(':')));
    const QString reason = signal.arguments().value(0).toString();
    if (!m_phones.contains(address)) {
        return;
    }
    qCInfo(KDECONNECT_CORE) << "Phone left Bluetooth:" << reason;
    if (reason != QLatin1String("org.bluez.Reason.Timeout")) {
        return;
    }

    auto query = QDBusMessage::createMethodCall(LOGIN1, SESSION_PATH, QStringLiteral("org.freedesktop.DBus.Properties"), QStringLiteral("Get"));
    query << SESSION << QStringLiteral("LockedHint");
    auto watcher = new QDBusPendingCallWatcher(QDBusConnection::systemBus().asyncCall(query), this);
    connect(watcher, &QDBusPendingCallWatcher::finished, this, [this, watcher, address] {
        watcher->deleteLater();
        const QDBusPendingReply<QDBusVariant> reply = *watcher;
        if (!reply.isError() && reply.value().variant().toBool()) {
            return; // already locked
        }
        m_leaving = address;
        m_grace.start();
        Q_EMIT aboutToLock();
    });
}

void WalkAwayLock::lock()
{
    qCInfo(KDECONNECT_CORE) << "Phone is out of reach, locking";
    m_lockedBy = m_leaving;
    m_sinceLock.start();
    QDBusConnection::systemBus().asyncCall(QDBusMessage::createMethodCall(LOGIN1, SESSION_PATH, SESSION, QStringLiteral("Lock")));
}

#include "moc_walkawaylock.cpp"
