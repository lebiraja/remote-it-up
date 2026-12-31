/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

/*
 * remote-it-up-screen: one run for each session of "Laptop screen". It holds the server in its
 * private network, the gate and the traffic between them, away from the service that starts it.
 *
 * The service writes lines to it: first the setup as JSON, then "open LOCAL PHONE" for each time the
 * phone may connect. It answers with "ready FINGERPRINT", "open PORT", "refused WHY", "connected",
 * "lost", "closed" and "failed CODE". When its input ends, for whatever reason, so does everything.
 */

#include "screengate.h"
#include "screenrelay.h"
#include "screenserver.h"

#include <QCoreApplication>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QPointer>
#include <QSocketNotifier>
#include <QSslSocket>

#include <cerrno>
#include <cstdio>
#include <unistd.h>

class Helper : public QObject
{
    Q_OBJECT

public:
    Helper()
        : m_input(STDIN_FILENO, QSocketNotifier::Read)
    {
        connect(&m_input, &QSocketNotifier::activated, this, &Helper::read);
    }

    ~Helper() override
    {
        delete m_relay;
    }

private:
    static void say(const QByteArray &line)
    {
        fwrite(line.constData(), 1, line.size(), stdout);
        fputc('\n', stdout);
        fflush(stdout);
    }

    static void fail(const char *code)
    {
        say(QByteArrayLiteral("failed ") + code);
        QCoreApplication::exit(1);
    }

    void read()
    {
        char buffer[4096];
        const ssize_t count = ::read(STDIN_FILENO, buffer, sizeof(buffer));
        if (count < 0 && errno == EINTR) {
            return;
        }
        if (count <= 0) {
            m_input.setEnabled(false);
            QCoreApplication::quit();
            return;
        }
        m_waiting.append(buffer, count);
        for (qsizetype end; (end = m_waiting.indexOf('\n')) >= 0;) {
            const QByteArray line = m_waiting.left(end);
            m_waiting.remove(0, end + 1);
            if (!m_server) {
                setUp(QJsonDocument::fromJson(line).object());
            } else if (line.startsWith("open ")) {
                open(line.split(' '));
            }
        }
    }

    void setUp(const QJsonObject &setup)
    {
        const auto pem = [&setup](const char *name) {
            return setup[QLatin1String(name)].toString().toLatin1();
        };
        const QByteArray keyPem = pem("key");
        QSslKey key(keyPem, QSsl::Ec);
        if (key.isNull()) {
            key = QSslKey(keyPem, QSsl::Rsa);
        }
        m_gate = new ScreenGate(QSslCertificate(pem("certificate")), key, QSslCertificate(pem("phone")), this);
        connect(m_gate, &ScreenGate::entered, this, &Helper::connectPhone);
        connect(m_gate, &ScreenGate::gaveUp, this, [] {
            say("closed");
        });
        connect(m_gate, &ScreenGate::refused, this, [](const QString &why) {
            say("refused " + why.toUtf8());
        });

        QStringList server;
        const auto words = setup[QLatin1String("server")].toArray();
        for (const auto &word : words) {
            server << word.toString();
        }
        const QString program = server.isEmpty() ? QString() : server.takeFirst();
        m_server = new ScreenServer(program, server, this);
        connect(m_server, &ScreenServer::ready, this, [this] {
            say("ready " + m_server->fingerprint());
        });
        connect(m_server, &ScreenServer::failed, this, [](const QString &why) {
            fprintf(stderr, "The screen server did not start: %s\n", qPrintable(why));
            fail("server-failed");
        });
        connect(m_server, &ScreenServer::ended, this, [] {
            fail("server-ended");
        });
        m_server->start(setup[QLatin1String("user")].toString(), setup[QLatin1String("password")].toString());
    }

    void open(const QByteArrayList &words)
    {
        // The phone asks again when it lost the connection, which it may notice first
        delete m_relay;
        if (words.size() != 3 || !m_gate->open(QHostAddress(QString::fromLatin1(words[1])), QHostAddress(QString::fromLatin1(words[2])))) {
            fail("port");
            return;
        }
        say("open " + QByteArray::number(m_gate->serverPort()));
    }

    void connectPhone(QSslSocket *phone)
    {
        QTcpSocket *server = m_server->connectToServer(this);
        if (!server) {
            delete phone;
            fail("server-ended");
            return;
        }
        m_relay = new ScreenRelay(phone, server, this);
        connect(m_relay, &ScreenRelay::ended, this, [this] {
            m_relay->deleteLater();
            m_relay = nullptr;
            say("lost");
        });
        say("connected");
    }

    QSocketNotifier m_input;
    QByteArray m_waiting;
    ScreenServer *m_server = nullptr;
    ScreenGate *m_gate = nullptr;
    QPointer<ScreenRelay> m_relay;
};

int main(int argc, char **argv)
{
    QCoreApplication app(argc, argv);
    Helper helper;
    return app.exec();
}

#include "screenhelper.moc"
