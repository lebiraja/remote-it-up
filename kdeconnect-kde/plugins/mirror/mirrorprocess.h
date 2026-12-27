/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QProcess>

/**
 * One run of the `mirrored` script, which finds the phone over adb and starts scrcpy.
 *
 * Modes: "screen" opens a window, "back" and "front" feed that camera to the virtual webcam.
 */
class MirrorProcess : public QProcess
{
    Q_OBJECT

public:
    /** @p address is where the phone is known to be, or empty. @p turn is for the webcam, see showCamera(). */
    MirrorProcess(const QString &script, const QString &mode, const QString &address, const QString &turn = QStringLiteral("0"), QObject *parent = nullptr);
    ~MirrorProcess() override;

    /**
     * Changes the picture of a running webcam. Apps that use it stay connected.
     * @p camera is "back" or "front", @p turn is 0, 90, 180 or 270, clockwise.
     * With "flip" before the number the picture is mirrored first and turned then.
     */
    void showCamera(const QString &camera, const QString &turn);

    /** Ends the script and everything it started. */
    void stop();

    static bool isMode(const QString &mode);
    static bool isWebcam(const QString &mode)
    {
        return mode != QLatin1String("screen");
    }

    /** What went wrong, for people: the script's last message and the advice below it. */
    static QString reason(const QString &output);

Q_SIGNALS:
    /** It ended by itself. @p error is empty if that was fine, eg. the window was closed. */
    void ended(const QString &error);

private:
    /** Ends what is left of the script's session. A scrcpy that hangs ignores a polite request. */
    void endGroup();

    qint64 m_group = 0;
};
