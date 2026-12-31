/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QElapsedTimer>
#include <QList>
#include <QProcess>
#include <QTemporaryDir>
#include <QTimer>

class QTcpSocket;

/**
 * gnome-remote-desktop in a private network of its own. Its port cannot be reached from outside,
 * nor by other programs on this laptop: the only ways in are the sockets that this class holds.
 *
 * It has its own settings, so GNOME's own remote desktop and the keyring are not touched.
 */
class ScreenServer : public QObject
{
    Q_OBJECT

public:
    static constexpr int READY_MS = 5000;

    ScreenServer(const QString &program, const QStringList &arguments, QObject *parent = nullptr);
    ~ScreenServer() override;

    /** Emits ready() or failed(). There is no way to start without the private network. */
    void start(const QString &user, const QString &password);

    /** A connection to the server, or null. */
    QTcpSocket *connectToServer(QObject *parent);

    /** SHA-256 of the certificate the server shows, made for this run. */
    QByteArray fingerprint() const
    {
        return m_fingerprint;
    }

    qint64 processId() const
    {
        return m_process.processId();
    }

    /**
     * Keeps the server on the graphics chip that draws the desktop. Otherwise it wakes a second one
     * and cannot share the picture with it. The folders are arguments for the tests.
     */
    static void chooseGraphics(QProcessEnvironment &environment, const QString &sys = QStringLiteral("/sys"), const QString &usr = QStringLiteral("/usr"));

Q_SIGNALS:
    void ready();
    void failed(const QString &why);
    /** It was ready and is gone now. */
    void ended();

private:
    bool writeSettings();
    void takeSockets(int channel);
    void lookForPort();
    void fail(const QString &why);

    QProcess m_process;
    QTemporaryDir m_folder;
    QTimer m_look;
    QElapsedTimer m_since;
    QList<int> m_sockets;
    QByteArray m_fingerprint;
    bool m_ready = false;
    bool m_over = false;
};
