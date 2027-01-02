/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QObject>
#include <QVariantMap>

#include <functional>

#include "kdeconnectcore_export.h"
#include "networkpacket.h"

/** Charger, battery, lock and lid, told by the system when they change. Nothing is polled. */
class KDECONNECTCORE_EXPORT LaptopState : public QObject
{
    Q_OBJECT

public:
    /** Without @p system it knows only what it is told with set(), for the tests. */
    LaptopState(bool system, QObject *parent);

    void set(const std::function<void(LaptopState &)> &change);

    bool charging() const;
    int battery() const; // -1 without one
    bool locked() const;
    bool lidClosed() const;

    NetworkPacket packet() const;
    void lock();

Q_SIGNALS:
    void changed();

private Q_SLOTS:
    void update();

public:
    // As UPower calls them
    QVariantMap power;
    QVariantMap device;
    bool isLocked = false;

private:
    const bool m_system;
};
