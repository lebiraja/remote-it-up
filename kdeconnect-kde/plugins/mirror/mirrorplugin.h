/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QMap>

#include <core/kdeconnectplugin.h>

class MirrorProcess;

/** Shows the phone's screen in a window and uses its cameras as a webcam. Runs nothing while neither is on. */
class MirrorPlugin : public KdeConnectPlugin
{
    Q_OBJECT
    Q_CLASSINFO("D-Bus Interface", "org.kde.kdeconnect.device.mirror")
    Q_PROPERTY(QStringList active READ active NOTIFY activeChanged)
    Q_PROPERTY(QStringList flipped READ flipped NOTIFY activeChanged)

public:
    using KdeConnectPlugin::KdeConnectPlugin;
    ~MirrorPlugin() override;

    /** The modes that are on: "screen", "back" or "front" */
    QStringList active() const;

    /** The cameras whose picture is mirrored, left to right: "back" or "front" */
    QStringList flipped() const;

    /** Turns a mode on or off. There is one webcam, so choosing the other camera replaces the first. */
    Q_SCRIPTABLE void toggle(const QString &mode);

    /** Turns the picture of the webcam a quarter clockwise, for a phone that stands upright. Remembered for each camera. */
    Q_SCRIPTABLE void turnCamera();

    /** Mirrors the picture of the webcam, left to right, or back. Remembered for each camera. */
    Q_SCRIPTABLE void flipCamera();

    /** Opens the window that shows the camera. It turns the camera on, and off again when it is closed. */
    Q_SCRIPTABLE void openCamera();

    QString dbusPath() const override;

Q_SIGNALS:
    Q_SCRIPTABLE void activeChanged();

private:
    void start(const QString &mode);
    void stop(const QString &mode);
    QString runningCamera() const;
    int degrees(const QString &camera) const;
    bool isFlipped(const QString &camera) const;
    QString turn(const QString &camera) const;
    void setTurn(const QString &camera, int degrees, bool flipped);

    QMap<QString, MirrorProcess *> m_running;
};
