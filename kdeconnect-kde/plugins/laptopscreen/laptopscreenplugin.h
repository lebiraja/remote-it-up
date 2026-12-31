/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QDeadlineTimer>
#include <QPointer>
#include <QTimer>

#include <core/kdeconnectplugin.h>

#include "screenauth.h"
#include "screensession.h"

class KNotification;

/**
 * Shows this laptop's screen on the phone and lets the phone control it.
 *
 * Being paired is only enough to ask. A session needs a signature that the phone makes with a
 * fingerprint, by a key that was accepted on this laptop. Nothing runs or listens without a session.
 */
class LaptopScreenPlugin : public KdeConnectPlugin
{
    Q_OBJECT
    Q_CLASSINFO("D-Bus Interface", "org.kde.kdeconnect.device.laptopscreen")
    Q_PROPERTY(bool active READ active NOTIFY activeChanged)
    Q_PROPERTY(bool allowed READ allowed NOTIFY activeChanged)

public:
    explicit LaptopScreenPlugin(QObject *parent, const QVariantList &args);
    ~LaptopScreenPlugin() override;

    /** This phone has a session: its picture is on, or about to be */
    bool active() const;

    /** This phone was accepted once, so its fingerprint is enough from then on */
    bool allowed() const;

    Q_SCRIPTABLE void stop();

    /** The laptop asks again before this phone's next session. */
    Q_SCRIPTABLE void forget();

    void receivePacket(const NetworkPacket &np) override;
    void connected() override;
    QString dbusPath() const override;

Q_SIGNALS:
    Q_SCRIPTABLE void activeChanged();

private Q_SLOTS:
    void sessionPropertiesChanged(const QString &interface, const QVariantMap &properties);
    void prepareForSleep(bool start);

private:
    void ask(const NetworkPacket &np);
    void signIn(const NetworkPacket &np);
    void question();
    void takeQuestionBack();
    void answer(bool allow);
    void begin();
    void adopt(ScreenSession *session);
    void reconnect(const QString &id);
    ScreenSession *mySession() const;
    /** Why no session can start now, as a code for the phone. Empty if it can. */
    QString obstacle();
    bool findAddresses();
    void sendEnd(const QString &reason);

    ScreenAuth m_auth;
    QByteArray m_offeredKey; // from the phone, proven by nothing yet
    QByteArray m_signedKey; // the one the question is about
    QPointer<KNotification> m_question;
    QTimer m_patience;
    QDeadlineTimer m_unlocking{0}; // until then the phone waits to hear that the laptop is unlocked
    QHostAddress m_local;
    QHostAddress m_phone;
};
