/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QHostAddress>
#include <QSslCertificate>
#include <QSslKey>
#include <QTcpServer>
#include <QTimer>

class QSslSocket;

/**
 * The only door to the laptop's screen. It is open for some seconds, on one address, for one
 * connection of the paired phone, which proves itself with its pairing certificate over TLS 1.3.
 */
class ScreenGate : public QTcpServer
{
    Q_OBJECT

public:
    // Inside the range the firewall is open for, below the ports that file transfers use
    static constexpr quint16 FIRST_PORT = 1730;
    static constexpr quint16 LAST_PORT = 1738;
    static constexpr int WAIT_MS = 20000;
    static constexpr int TRIES = 3;

    ScreenGate(const QSslCertificate &laptop, const QSslKey &key, const QSslCertificate &phone, QObject *parent = nullptr);

    /** Waits on @p local for the phone, which has the address @p phone. Returns false if there is no free port. */
    bool open(const QHostAddress &local, const QHostAddress &phone, int waitMs = WAIT_MS);

Q_SIGNALS:
    /** The phone is in and the door is closed. The receiver owns the socket. */
    void entered(QSslSocket *phone);
    void refused(const QString &why);
    /** Nobody came in, and the door is closed. */
    void gaveUp();

protected:
    void incomingConnection(qintptr descriptor) override;

private:
    void shut();
    void refuse(QSslSocket *socket, const QString &why);

    const QSslCertificate m_laptop;
    const QSslKey m_key;
    const QSslCertificate m_phone;
    QHostAddress m_address;
    QTimer m_wait;
    QList<QSslSocket *> m_talking;
    int m_failed = 0;
};
