/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QPointer>
#include <QThread>
#include <QVideoSink>
#include <QtQml/qqmlregistration.h>

#include <atomic>
#include <memory>

/**
 * The picture that `mirrored` writes to the virtual webcam, for a VideoOutput.
 *
 * Qt's own camera class looks for cameras only when a device node appears. This one exists all the
 * time and just turns into a camera while something writes to it, so it is read directly.
 * The driver lets one program read at a time: while a call uses the webcam, nothing arrives here.
 */
class CameraFeed : public QObject
{
    Q_OBJECT
    QML_ELEMENT
    Q_PROPERTY(QVideoSink *sink MEMBER m_sink NOTIFY sinkChanged)
    /** Set to false to let go of the device: the writer cannot change its format while it is being read */
    Q_PROPERTY(bool running READ running WRITE setRunning NOTIFY runningChanged)
    /** Pictures are arriving */
    Q_PROPERTY(bool live READ live NOTIFY liveChanged)
    /** Another program is using the webcam */
    Q_PROPERTY(bool busy READ busy NOTIFY busyChanged)

public:
    explicit CameraFeed(QObject *parent = nullptr);
    ~CameraFeed() override;

    bool running() const;
    void setRunning(bool running);
    bool live() const;
    bool busy() const;

    /** The node of the virtual webcam, or empty. @p sysfs and the variable REMOTEITUP_CAMERA are for tests. */
    static QString findDevice(const QString &sysfs = QStringLiteral("/sys/class/video4linux"));

Q_SIGNALS:
    void sinkChanged();
    void runningChanged();
    void liveChanged();
    void busyChanged();

private:
    void read(const std::shared_ptr<std::atomic_bool> &stop, QVideoSink *sink);
    void setLive(bool live);
    void setBusy(bool busy);

    QPointer<QVideoSink> m_sink;
    std::unique_ptr<QThread> m_thread;
    std::shared_ptr<std::atomic_bool> m_stop;
    bool m_live = false;
    bool m_busy = false;
};
