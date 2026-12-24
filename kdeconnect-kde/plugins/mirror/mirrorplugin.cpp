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
    if (m_running.contains(mode)) {
        stop(mode);
    } else {
        if (MirrorProcess::isWebcam(mode)) {
            stop(mode == QLatin1String("back") ? QStringLiteral("front") : QStringLiteral("back"));
        }
        start(mode);
    }
    Q_EMIT activeChanged();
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

    auto process = new MirrorProcess(qEnvironmentVariable("REMOTEITUP_MIRRORED", QStringLiteral("/usr/bin/mirrored")), mode, address, this);
    m_running[mode] = process;
    connect(
        process,
        &MirrorProcess::ended,
        this,
        [this, mode, process](const QString &error) {
            if (m_running.value(mode) != process) {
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
