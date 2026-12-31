/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QObject>

class QSslSocket;
class QTcpSocket;

/** Passes one session on, both ways, and keeps little in memory: what waits here is late. */
class ScreenRelay : public QObject
{
    Q_OBJECT

public:
    /** Takes both sockets. */
    ScreenRelay(QSslSocket *phone, QTcpSocket *server, QObject *parent = nullptr);

Q_SIGNALS:
    void ended();

private:
    void pump(QTcpSocket *from, QTcpSocket *to);

    QSslSocket *m_phone;
    QTcpSocket *m_server;
    bool m_over = false;
};
