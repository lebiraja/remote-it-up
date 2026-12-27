/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QObject>
#include <QtQml/qqmlregistration.h>

/** Turns the phone's cameras on and off through the laptop service. See plugins/mirror. */
class CameraControl : public QObject
{
    Q_OBJECT
    QML_ELEMENT
    /** The phone's id. */
    Q_PROPERTY(QString device MEMBER m_device WRITE setDevice NOTIFY deviceChanged REQUIRED)
    /** "back", "front", or empty while no camera is on */
    Q_PROPERTY(QString active READ active NOTIFY activeChanged)

public:
    using QObject::QObject;

    void setDevice(const QString &device);
    QString active() const;

    /** Turns that camera on, in place of the other one. */
    Q_INVOKABLE void show(const QString &camera);
    /** Turns the picture a quarter clockwise, also for an app that is using the webcam. */
    Q_INVOKABLE void turn();
    /** Mirrors the picture, left to right, or back. */
    Q_INVOKABLE void flip();
    /** Turns the camera off and waits until that has reached the service. */
    Q_INVOKABLE void stop();

    /** The first phone in reach, or empty. */
    static QString firstPhone();

Q_SIGNALS:
    void deviceChanged();
    void activeChanged();

private Q_SLOTS:
    void refresh();

private:
    QString path() const;

    QString m_device;
    QString m_active;
};
