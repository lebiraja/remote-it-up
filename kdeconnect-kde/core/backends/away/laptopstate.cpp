/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "laptopstate.h"

#include <QDBusConnection>
#include <QDBusMessage>
#include <QDBusPendingCallWatcher>
#include <QDBusPendingReply>

using namespace Qt::StringLiterals;

static const QString UPOWER = u"org.freedesktop.UPower"_s;
static const QString UPOWER_PATH = u"/org/freedesktop/UPower"_s;
static const QString BATTERY_PATH = u"/org/freedesktop/UPower/devices/DisplayDevice"_s;
static const QString LOGIN1 = u"org.freedesktop.login1"_s;
static const QString SESSION_PATH = u"/org/freedesktop/login1/session/auto"_s;
static const QString PROPERTIES = u"org.freedesktop.DBus.Properties"_s;

LaptopState::LaptopState(bool system, QObject *parent)
    : QObject(parent)
    , m_system(system)
{
    if (!system) {
        return;
    }
    QDBusConnection bus = QDBusConnection::systemBus();
    bus.connect(UPOWER, UPOWER_PATH, PROPERTIES, u"PropertiesChanged"_s, this, SLOT(update()));
    bus.connect(UPOWER, BATTERY_PATH, PROPERTIES, u"PropertiesChanged"_s, this, SLOT(update()));
    bus.connect(LOGIN1, QString(), PROPERTIES, u"PropertiesChanged"_s, this, SLOT(update()));
    update();
}

void LaptopState::set(const std::function<void(LaptopState &)> &change)
{
    const QVariantMap before = packet().body();
    change(*this);
    if (packet().body() != before) {
        Q_EMIT changed();
    }
}

void LaptopState::update()
{
    const auto read = [this](const QString &service, const QString &path, const QString &interface, auto use) {
        QDBusMessage call = QDBusMessage::createMethodCall(service, path, PROPERTIES, u"GetAll"_s);
        call << interface;
        auto watcher = new QDBusPendingCallWatcher(QDBusConnection::systemBus().asyncCall(call), this);
        connect(watcher, &QDBusPendingCallWatcher::finished, this, [this, watcher, use] {
            watcher->deleteLater();
            const QDBusPendingReply<QVariantMap> reply = *watcher;
            if (reply.isError()) {
                return;
            }
            set([&](LaptopState &) {
                use(reply.value());
            });
        });
    };
    read(UPOWER, UPOWER_PATH, UPOWER, [this](const QVariantMap &all) {
        power = all;
    });
    read(UPOWER, BATTERY_PATH, UPOWER + u".Device"_s, [this](const QVariantMap &all) {
        device = all;
    });
    read(LOGIN1, SESSION_PATH, LOGIN1 + u".Session"_s, [this](const QVariantMap &all) {
        isLocked = all.value(u"LockedHint"_s).toBool();
    });
}

bool LaptopState::charging() const
{
    return !power.value(u"OnBattery"_s).toBool();
}

int LaptopState::battery() const
{
    return device.value(u"IsPresent"_s).toBool() ? qRound(device.value(u"Percentage"_s).toDouble()) : -1;
}

bool LaptopState::locked() const
{
    return isLocked;
}

bool LaptopState::lidClosed() const
{
    return power.value(u"LidIsClosed"_s).toBool();
}

NetworkPacket LaptopState::packet() const
{
    return NetworkPacket(u"kdeconnect.remoteitup.away.laptop"_s,
                         {{u"charging"_s, charging()}, {u"battery"_s, battery()}, {u"locked"_s, isLocked}, {u"lidClosed"_s, lidClosed()}});
}

void LaptopState::lock()
{
    if (!m_system) {
        isLocked = true;
        return;
    }
    QDBusConnection::systemBus().asyncCall(QDBusMessage::createMethodCall(LOGIN1, SESSION_PATH, LOGIN1 + u".Session"_s, u"Lock"_s));
}

#include "moc_laptopstate.cpp"
