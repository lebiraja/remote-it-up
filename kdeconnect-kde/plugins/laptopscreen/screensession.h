/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QHostAddress>
#include <QProcess>
#include <QSslCertificate>
#include <QSslKey>
#include <QTimer>

/**
 * One phone on this laptop's screen, from the accepted fingerprint to the end. There is never more
 * than one. It outlives a short loss of the connection, but nothing else.
 */
class ScreenSession : public QObject
{
    Q_OBJECT

public:
    static constexpr int BACK_MS = 20000; // how long a phone that dropped out may come back
    static constexpr int MAX_RETURNS = 20;

    struct Setup {
        QString deviceId;
        QStringList server; // program and arguments
        QSslCertificate laptop;
        QSslKey key;
        QSslCertificate phone;
    };

    /** What the phone needs to connect. Goes over the paired link only. */
    struct Door {
        quint16 port = 0;
        QString user;
        QString password;
        QString fingerprint;
    };

    ScreenSession(const QString &helper, const Setup &setup, QObject *parent = nullptr);
    ~ScreenSession() override;

    static ScreenSession *current();

    /** Starts the server, then opens the gate between these two addresses. */
    void start(const QHostAddress &local, const QHostAddress &phone);

    /** Lets the same phone in again after it lost the connection. */
    void reopen(const QHostAddress &local, const QHostAddress &phone);

    /** The link to the phone is gone. Without a reopen() soon, the session ends. */
    void phoneAway();
    void phoneBack();

    /** Closes everything at once. ended() follows with @p reason, unless it was over already. */
    void end(const QString &reason);

    QString id() const
    {
        return m_id;
    }
    QString deviceId() const
    {
        return m_setup.deviceId;
    }
    bool isLive() const
    {
        return m_live;
    }

Q_SIGNALS:
    void opened(const ScreenSession::Door &door);
    void liveChanged(bool live);
    void refused(const QString &why);
    void ended(const QString &reason);

private:
    void launch();
    void read();
    void setLive(bool live);

    const QString m_helper;
    const Setup m_setup;
    const QString m_id;
    QHostAddress m_local;
    QHostAddress m_phone;
    QProcess *m_process = nullptr;
    QString m_password;
    QString m_fingerprint;
    QTimer m_back;
    QTimer m_away;
    int m_returns = 0;
    bool m_live = false;
    bool m_restarted = false;
    bool m_over = false;
};
