/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QPointer>
#include <QTimer>

#include <core/kdeconnectplugin.h>

class AwayLinkProvider;
class KNotification;

/**
 * What has to happen near: accepting the phone for Away, and the check before leaving.
 * Nothing from AwayDeviceLink ever gets here, as AwayRules refuses these packets.
 */
class AwayPlugin : public KdeConnectPlugin
{
    Q_OBJECT

public:
    AwayPlugin(QObject *parent, const QVariantList &args);
    ~AwayPlugin() override;

    void receivePacket(const NetworkPacket &np) override;
    void connected() override;

private:
    void enroll(const NetworkPacket &np);
    void answer(bool allow);
    void takeQuestionBack();
    void sendSetup();
    void sendClosed(const QString &reason);
    void sendChecks();
    void sendState();

    AwayLinkProvider *const m_away;
    QPointer<KNotification> m_question;
    QTimer m_patience;
    QByteArray m_key;
    QByteArray m_request;
};
