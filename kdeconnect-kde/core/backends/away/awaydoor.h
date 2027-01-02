/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QLocalSocket>
#include <QTimer>

#include "deviceinfo.h"
#include "phoneauth.h"

/**
 * The time between "the phone is connected" and "it may do something". The carrier has already proven
 * that it is the paired phone. Here the phone also has to show that its owner holds it: a fingerprint,
 * as a signature from its Keystore. Until then it learns only the state of the laptop.
 * See docs/away/protocol.md, section 5.
 */
class AwayDoor : public QObject
{
    Q_OBJECT

public:
    /** @p key is the one that was accepted on this laptop, @p returning a phone that was lost for a moment */
    AwayDoor(QLocalSocket *socket, const DeviceInfo &phone, const QByteArray &key, bool returning, QObject *parent);

    void tell(NetworkPacket &np);

    /** The socket, for the link that comes after this */
    QLocalSocket *takeSocket();

Q_SIGNALS:
    /** It could have come back without a fingerprint, but it is a new call */
    void startsAnew();
    void opened(const DeviceInfo &phone);
    void failed();

private:
    void read();
    void handle(const NetworkPacket &np);
    void answer(const QString &state, const QVariantMap &more = {});

    QLocalSocket *m_socket;
    DeviceInfo m_phone;
    const QByteArray m_key;
    bool m_returning;
    PhoneAuth m_auth{"away"};
    QTimer m_patience;
    bool m_greeted = false;
    int m_wrong = 0;
};
