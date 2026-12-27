/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "mirrorplugin.h"

#include <KLocalizedString>
#include <KPluginFactory>

#include <QCoreApplication>
#include <QProcess>
#include <QStandardPaths>

#include <algorithm>

#include "mirrorprocess.h"
#include "plugin_mirror_debug.h"
#include <core/daemon.h>
#include <core/device.h>

K_PLUGIN_CLASS_WITH_JSON(MirrorPlugin, "kdeconnect_mirror.json")

MirrorPlugin::~MirrorPlugin()
{
    qDeleteAll(m_running);
}

QStringList MirrorPlugin::active() const
{
    return m_running.keys();
}

void MirrorPlugin::toggle(const QString &mode)
{
    if (!MirrorProcess::isMode(mode)) {
        return;
    }
    const QString other = mode == QLatin1String("back") ? QStringLiteral("front") : QStringLiteral("back");
    if (m_running.contains(mode)) {
        stop(mode);
    } else if (MirrorProcess::isWebcam(mode) && m_running.contains(other)) {
        // The same process goes on, so that a call does not lose the webcam
        MirrorProcess *process = m_running.take(other);
        m_running[mode] = process;
        process->showCamera(mode, turn(mode));
    } else {
        start(mode);
    }
    Q_EMIT activeChanged();
}

QString MirrorPlugin::runningCamera() const
{
    const auto modes = m_running.keys();
    const auto found = std::ranges::find_if(modes, &MirrorProcess::isWebcam);
    return found == modes.end() ? QString() : *found;
}

int MirrorPlugin::degrees(const QString &camera) const
{
    return config()->getInt(QStringLiteral("turn_") + camera, 0);
}

bool MirrorPlugin::isFlipped(const QString &camera) const
{
    return config()->getBool(QStringLiteral("flip_") + camera, false);
}

QStringList MirrorPlugin::flipped() const
{
    QStringList cameras{QStringLiteral("back"), QStringLiteral("front")};
    cameras.removeIf([this](const QString &camera) {
        return !isFlipped(camera);
    });
    return cameras;
}

QString MirrorPlugin::turn(const QString &camera) const
{
    return (isFlipped(camera) ? QStringLiteral("flip") : QString()) + QString::number(degrees(camera));
}

void MirrorPlugin::setTurn(const QString &camera, int degrees, bool flipped)
{
    config()->set(QStringLiteral("turn_") + camera, degrees % 360);
    config()->set(QStringLiteral("flip_") + camera, flipped);
    m_running[camera]->showCamera(camera, turn(camera));
    Q_EMIT activeChanged();
}

void MirrorPlugin::turnCamera()
{
    if (const QString camera = runningCamera(); !camera.isEmpty()) {
        setTurn(camera, degrees(camera) + 90, isFlipped(camera));
    }
}

void MirrorPlugin::flipCamera()
{
    if (const QString camera = runningCamera(); !camera.isEmpty()) {
        // scrcpy mirrors before it turns. To mirror what is seen now, the turn has to go the other way.
        setTurn(camera, 360 - degrees(camera), !isFlipped(camera));
    }
}

void MirrorPlugin::openCamera()
{
    const QString name = QStringLiteral("remote-it-up-camera");
    QString program = QStandardPaths::findExecutable(name, {QCoreApplication::applicationDirPath()});
    if (program.isEmpty()) {
        program = QStandardPaths::findExecutable(name);
    }
    if (program.isEmpty() || !QProcess::startDetached(program, {QStringLiteral("--device"), device()->id()})) {
        qCWarning(KDECONNECT_PLUGIN_MIRROR) << "Could not start" << name;
    }
}

void MirrorPlugin::start(const QString &mode)
{
    bool isIPv4 = false;
    const quint32 ip = device()->getLocalIpAddress().toIPv4Address(&isIPv4);
    const QString address = isIPv4 && ip != 0 ? QHostAddress(ip).toString() : QString();

    auto process = new MirrorProcess(qEnvironmentVariable("REMOTEITUP_MIRRORED", QStringLiteral("/usr/bin/mirrored")), mode, address, turn(mode), this);
    m_running[mode] = process;
    connect(
        process,
        &MirrorProcess::ended,
        this,
        [this, process](const QString &error) {
            const QString mode = m_running.key(process);
            if (mode.isEmpty()) {
                return;
            }
            m_running.remove(mode);
            process->deleteLater();
            if (!error.isEmpty()) {
                qCWarning(KDECONNECT_PLUGIN_MIRROR) << mode << "ended:" << error;
                Daemon::instance()->sendSimpleNotification(QStringLiteral("error"), device()->name(), error, QStringLiteral("dialog-error"));
            }
            Q_EMIT activeChanged();
        },
        Qt::QueuedConnection);
    process->start();
}

void MirrorPlugin::stop(const QString &mode)
{
    delete m_running.take(mode);
}

QString MirrorPlugin::dbusPath() const
{
    return QLatin1String("/modules/kdeconnect/devices/%1/mirror").arg(device()->id());
}

#include "mirrorplugin.moc"
#include "moc_mirrorplugin.cpp"
