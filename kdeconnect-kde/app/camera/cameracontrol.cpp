/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "cameracontrol.h"

#include <QDBusConnection>
#include <QDBusMessage>
#include <QDBusReply>
#include <QDBusVariant>

using namespace Qt::StringLiterals;

namespace
{
const QString SERVICE = u"org.kde.kdeconnect"_s;
const QString MIRROR = u"org.kde.kdeconnect.device.mirror"_s;
constexpr int TIMEOUT_MS = 5000;
}

QString CameraControl::path() const
{
    return u"/modules/kdeconnect/devices/%1/mirror"_s.arg(m_device);
}

void CameraControl::setDevice(const QString &device)
{
    if (device == m_device) {
        return;
    }
    m_device = device;
    QDBusConnection::sessionBus().connect(SERVICE, path(), MIRROR, u"activeChanged"_s, this, SLOT(refresh()));
    refresh();
    Q_EMIT deviceChanged();
}

QString CameraControl::active() const
{
    return m_active;
}

void CameraControl::refresh()
{
    auto call = QDBusMessage::createMethodCall(SERVICE, path(), u"org.freedesktop.DBus.Properties"_s, u"Get"_s);
    call << MIRROR << u"active"_s;
    const QDBusReply<QDBusVariant> reply = QDBusConnection::sessionBus().call(call, QDBus::Block, TIMEOUT_MS);
    const QStringList modes = reply.value().variant().toStringList();
    const QString active = modes.contains("back"_L1) ? u"back"_s : modes.contains("front"_L1) ? u"front"_s : QString();
    if (active != m_active) {
        m_active = active;
        Q_EMIT activeChanged();
    }
}

void CameraControl::show(const QString &camera)
{
    refresh();
    if (camera == m_active) {
        return;
    }
    auto call = QDBusMessage::createMethodCall(SERVICE, path(), MIRROR, u"toggle"_s);
    call << camera;
    QDBusConnection::sessionBus().call(call, QDBus::Block, TIMEOUT_MS);
    refresh();
}

void CameraControl::turn()
{
    QDBusConnection::sessionBus().call(QDBusMessage::createMethodCall(SERVICE, path(), MIRROR, u"turnCamera"_s), QDBus::Block, TIMEOUT_MS);
}

void CameraControl::flip()
{
    QDBusConnection::sessionBus().call(QDBusMessage::createMethodCall(SERVICE, path(), MIRROR, u"flipCamera"_s), QDBus::Block, TIMEOUT_MS);
}

void CameraControl::stop()
{
    refresh();
    if (m_active.isEmpty()) {
        return;
    }
    auto call = QDBusMessage::createMethodCall(SERVICE, path(), MIRROR, u"toggle"_s);
    call << m_active;
    QDBusConnection::sessionBus().call(call, QDBus::Block, TIMEOUT_MS);
    refresh();
}

QString CameraControl::firstPhone()
{
    auto call = QDBusMessage::createMethodCall(SERVICE, u"/modules/kdeconnect"_s, u"org.kde.kdeconnect.daemon"_s, u"devices"_s);
    call << true << true;
    const QDBusReply<QStringList> reply = QDBusConnection::sessionBus().call(call, QDBus::Block, TIMEOUT_MS);
    return reply.value().value(0);
}

#include "moc_cameracontrol.cpp"
