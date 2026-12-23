/**
 * SPDX-FileCopyrightText: 2025 Rob Emery <git@mintsoft.net>
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "bluetoothlinkprovider.h"

#include <QCoreApplication>
#include <QLocalSocket>

#ifdef Q_OS_LINUX
#include <QDBusConnection>
#include <QDBusConnectionInterface>
#include <QDBusPendingCallWatcher>
#include <QDBusServiceWatcher>
#endif

#include "bluetoothlinkproviderimpl.h"
#include "core_debug.h"
#include "daemon.h"
#include "kdeconnectconfig.h"
#include "walkawaylock.h"

#ifdef Q_OS_LINUX
static const QString BLUEZ_SERVICE = QStringLiteral("org.bluez");
#endif

BluetoothLinkProvider::BluetoothLinkProvider(bool isDisabled)
    : wrappedInstance(nullptr)
    , connectTimer(new QTimer(this))
    , started(false)
    , enabled(!isDisabled)
#ifdef Q_OS_LINUX
    , bluezRunning(false)
#endif
{
    connectTimer->setSingleShot(true);
    connect(connectTimer, &QTimer::timeout, this, &BluetoothLinkProvider::callPhones);

#ifdef Q_OS_LINUX
    // Qt Bluetooth makes blocking DBus calls to BlueZ, which gets DBus-activated if it's not running.
    // If it takes long to start, we could block here for 25 seconds (dbus default timeout).
    // Instead, wait for it to start asynchronously.
    auto bluezWatcher = new QDBusServiceWatcher(BLUEZ_SERVICE,
                                                QDBusConnection::systemBus(),
                                                QDBusServiceWatcher::WatchForRegistration | QDBusServiceWatcher::WatchForUnregistration,
                                                this);
    connect(bluezWatcher, &QDBusServiceWatcher::serviceRegistered, this, [this]() {
        qCDebug(KDECONNECT_CORE) << "BlueZ started";
        bluezRunning = true;
        updateImpl();
    });
    connect(bluezWatcher, &QDBusServiceWatcher::serviceUnregistered, this, [this]() {
        qCDebug(KDECONNECT_CORE) << "BlueZ stopped";
        bluezRunning = false;
        updateImpl();
    });
    // Query the initial state
    if (QDBusConnectionInterface *bus = QDBusConnection::systemBus().interface()) {
        bluezRunning = bus->isServiceRegistered(BLUEZ_SERVICE);
    }
#endif
}

BluetoothLinkProvider::~BluetoothLinkProvider()
{
}

void BluetoothLinkProvider::enable()
{
    enabled = true;
#ifdef Q_OS_LINUX
    startBluezAsync();
#endif
    updateImpl();
}

void BluetoothLinkProvider::disable()
{
    enabled = false;
    updateImpl();
}

void BluetoothLinkProvider::onStart()
{
    started = true;
#ifdef Q_OS_LINUX
    startBluezAsync();
#endif
    updateImpl();
}

void BluetoothLinkProvider::onStop()
{
    started = false;
    updateImpl();
}

void BluetoothLinkProvider::onNetworkChange()
{
    if (wrappedInstance) {
        wrappedInstance->onNetworkChange();
        callPhonesSoon();
    }
}

void BluetoothLinkProvider::onLinkDestroyed(const QString &a, DeviceLink *b)
{
    if (wrappedInstance) {
        wrappedInstance->onLinkDestroyed(a, b);
        callPhonesSoon();
    }
}

void BluetoothLinkProvider::onNewDeviceLink(DeviceLink *link)
{
    Q_EMIT LinkProvider::connectionReceived(link);
}

#ifdef Q_OS_LINUX
void BluetoothLinkProvider::startBluezAsync()
{
    if (!started || !enabled || bluezRunning) {
        return;
    }
    QDBusConnectionInterface *bus = QDBusConnection::systemBus().interface();
    if (!bus) {
        return;
    }
    // bluezWatcher will update bluezRunning if it starts
    QDBusPendingCall call = bus->asyncCall(QStringLiteral("StartServiceByName"), BLUEZ_SERVICE, 0u);
    auto watcher = new QDBusPendingCallWatcher(call, this);
    connect(watcher, &QDBusPendingCallWatcher::finished, this, [watcher]() {
        watcher->deleteLater();
        if (watcher->isError()) {
            qCWarning(KDECONNECT_CORE) << "Could not start BlueZ:" << watcher->error().message();
        }
    });
}
#endif

static const int FIRST_CALL_MS = 3000; // Wi-Fi gets a head start
static const int SLOWEST_CALL_MS = 5 * 60 * 1000;
static const int SLOWEST_CALL_AFTER_LOCK_MS = 45 * 1000; // someone is likely to walk back in
static const int LOCK_GRACE_MS = 8000; // enough to connect again after a glitch

void BluetoothLinkProvider::callPhonesSoon()
{
    if (wrappedInstance) {
        connectTimer->start(FIRST_CALL_MS);
    }
}

void BluetoothLinkProvider::callPhones()
{
    // Wi-Fi is preferred, but Bluetooth stays connected as well: it takes over at once and it is
    // what tells that the phone left. Calling an absent phone keeps the radio busy for some
    // seconds, so do it less and less often until something changes.
    if (!wrappedInstance || wrappedInstance->hasLinks()) {
        return;
    }
    wrappedInstance->dialPairedPhones();
    const int slowest = walkAwayLock && walkAwayLock->isExpectingPhone() ? SLOWEST_CALL_AFTER_LOCK_MS : SLOWEST_CALL_MS;
    connectTimer->start(qBound(FIRST_CALL_MS, connectTimer->interval() * 2, slowest));
}

/** Root's helper listens here. It rings the phone, and unlocks only for a signed fingerprint approval. */
static void askForFinger()
{
    auto socket = new QLocalSocket(qApp);
    QObject::connect(socket, &QLocalSocket::disconnected, socket, &QObject::deleteLater);
    QObject::connect(socket, &QLocalSocket::errorOccurred, socket, [socket](QLocalSocket::LocalSocketError error) {
        if (error != QLocalSocket::PeerClosedError) {
            qCInfo(KDECONNECT_CORE) << "Not asking for a fingerprint:" << socket->errorString();
            socket->deleteLater();
        }
    });
    socket->connectToServer(QStringLiteral("/run/phonesudo-return.sock"));
}

void BluetoothLinkProvider::updateImpl()
{
    // Creates or destroys wrappedInstance, which should exist only when started, enabled and BlueZ is running
#ifdef Q_OS_LINUX
    const bool shouldRun = started && enabled && bluezRunning;
#else
    const bool shouldRun = started && enabled;
#endif

    if (shouldRun && !wrappedInstance) {
        qCDebug(KDECONNECT_CORE) << "Starting the Bluetooth link provider";
        wrappedInstance = new BluetoothLinkProviderImpl(false, this);
        connect(wrappedInstance, &BluetoothLinkProviderImpl::connectionReceived, this, &BluetoothLinkProvider::onNewDeviceLink);
        wrappedInstance->onStart();
        if (!walkAwayLock && KdeConnectConfig::instance().lockWhenPhoneLeaves()) {
            walkAwayLock = new WalkAwayLock(LOCK_GRACE_MS, this);
            connect(walkAwayLock, &WalkAwayLock::aboutToLock, this, [this] {
                Daemon::instance()->sendSimpleNotification(QStringLiteral("phoneLeft"),
                                                           i18n("Phone out of reach"),
                                                           i18n("Locking the screen in a few seconds"),
                                                           QStringLiteral("system-lock-screen"));
                connectTimer->start(0); // in case it was only a glitch
            });
            connect(walkAwayLock, &WalkAwayLock::phoneReturned, this, &askForFinger);
        }
        if (walkAwayLock) {
            connect(wrappedInstance, &BluetoothLinkProviderImpl::trustedPhoneConnected, walkAwayLock, &WalkAwayLock::phoneConnected);
        }
        connect(Daemon::instance(), &Daemon::deviceVisibilityChanged, this, &BluetoothLinkProvider::callPhonesSoon, Qt::UniqueConnection);
        callPhonesSoon();
    } else if (!shouldRun && wrappedInstance) {
#ifdef Q_OS_MACOS
        // QtBluetooth on macOS keeps a dangling listener after the QBluetoothServer is destroyed,
        // which crashes on the next incoming connection. Keep running until KDE Connect is restarted.
        qCInfo(KDECONNECT_CORE) << "Bluetooth will be stopped the next time KDE Connect is restarted";
        return;
#endif
        qCDebug(KDECONNECT_CORE) << "Stopping the Bluetooth link provider";
        connectTimer->stop();
#ifdef Q_OS_LINUX
        // Unregister our service cleanly, unless BlueZ is gone and the call could block
        if (bluezRunning)
#endif
        {
            wrappedInstance->onStop();
        }
        delete wrappedInstance;
        wrappedInstance = nullptr;
    }
}
