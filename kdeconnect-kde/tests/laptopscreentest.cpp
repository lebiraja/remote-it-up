/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "../plugins/laptopscreen/screenauth.h"
#include "../plugins/laptopscreen/screengate.h"
#include "../plugins/laptopscreen/screenserver.h"
#include "../plugins/laptopscreen/screensession.h"
#include <core/sslhelper.h>

#include <QCoreApplication>
#include <QDir>
#include <QSignalSpy>
#include <QSslConfiguration>
#include <QSslSocket>
#include <QTcpServer>
#include <QTemporaryDir>
#include <QTest>

#include <csignal>

#include <openssl/evp.h>
#include <openssl/pem.h>

struct Identity {
    QSslKey key;
    QSslCertificate certificate;
};

static Identity makeIdentity(const char *name)
{
    const QSslKey key = SslHelper::generateEcPrivateKey();
    return {key, SslHelper::generateSelfSignedCertificate(key, QString::fromLatin1(name))};
}

/** What the phone's Keystore does */
static QByteArray sign(EVP_PKEY *key, const QByteArray &message)
{
    EVP_MD_CTX *context = EVP_MD_CTX_new();
    size_t size = 0;
    const auto data = reinterpret_cast<const unsigned char *>(message.constData());
    EVP_DigestSignInit(context, nullptr, EVP_sha256(), nullptr, key);
    EVP_DigestSign(context, nullptr, &size, data, message.size());
    QByteArray signature(size, 0);
    EVP_DigestSign(context, reinterpret_cast<unsigned char *>(signature.data()), &size, data, message.size());
    EVP_MD_CTX_free(context);
    return signature.left(size);
}

static QByteArray publicKey(EVP_PKEY *key)
{
    unsigned char *der = nullptr;
    const int size = i2d_PUBKEY(key, &der);
    const QByteArray result(reinterpret_cast<const char *>(der), size);
    OPENSSL_free(der);
    return result;
}

/** Stands in for gnome-remote-desktop: tells its password and repeats what it hears. */
static int runServer(const QByteArray &mode)
{
    QTcpServer server;
    if (mode == "deaf") {
        return QCoreApplication::exec();
    }
    server.listen(QHostAddress::Any, 3389);
    QObject::connect(&server, &QTcpServer::newConnection, &server, [&server] {
        QTcpSocket *socket = server.nextPendingConnection();
        socket->write(qgetenv("GNOME_REMOTE_DESKTOP_TEST_RDP_PASSWORD") + ' ' + QByteArray::number(QCoreApplication::applicationPid()) + '\n');
        QObject::connect(socket, &QTcpSocket::readyRead, socket, [socket] {
            const QByteArray heard = socket->readAll();
            if (heard.contains("crash")) {
                ::_exit(1);
            }
            socket->write(heard);
        });
    });
    return QCoreApplication::exec();
}

class LaptopScreenTest : public QObject
{
    Q_OBJECT

private:
    const Identity m_laptop = makeIdentity("laptop");
    const Identity m_phone = makeIdentity("phone");
    const Identity m_stranger = makeIdentity("stranger");
    const QTemporaryDir m_run;
    const QHostAddress m_here{QHostAddress::LocalHost};

    /** Connects like the phone app does. Returns whether it was let in. */
    static bool enter(QSslSocket &socket, const Identity &who, quint16 port, QSsl::SslProtocol protocol = QSsl::TlsV1_3OrLater)
    {
        QSslConfiguration tls;
        tls.setProtocol(protocol);
        tls.setPeerVerifyMode(QSslSocket::QueryPeer);
        if (!who.certificate.isNull()) {
            tls.setLocalCertificate(who.certificate);
            tls.setPrivateKey(who.key);
        }
        socket.setSslConfiguration(tls);
        socket.connectToHostEncrypted(QStringLiteral("127.0.0.1"), port);
        // With TLS 1.3 the client is done first, so wait for what the other side makes of it
        QSignalSpy gone(&socket, &QSslSocket::disconnected);
        QSignalSpy failed(&socket, &QSslSocket::errorOccurred);
        return QTest::qWaitFor([&] { return socket.isEncrypted() || !failed.isEmpty(); }, 3000) && failed.isEmpty() && !QTest::qWaitFor([&] { return !gone.isEmpty() || !failed.isEmpty(); }, 200);
    }

    ScreenSession::Setup setup(const char *mode) const
    {
        return {QStringLiteral("test"), {QCoreApplication::applicationFilePath(), QStringLiteral("--server"), QLatin1String(mode)}, m_laptop.certificate, m_laptop.key, m_phone.certificate};
    }

    static bool isAlive(qint64 pid)
    {
        return ::kill(static_cast<pid_t>(pid), 0) == 0;
    }

    /** Reads the stand-in's greeting. */
    static QByteArrayList greeting(QSslSocket &socket)
    {
        const bool spoke = QTest::qWaitFor([&] { return socket.canReadLine(); }, 3000);
        return (spoke ? socket.readLine() : QByteArray("? 0")).trimmed().split(' ');
    }

private Q_SLOTS:
    void initTestCase()
    {
        qRegisterMetaType<ScreenSession::Door>();
        QVERIFY(m_run.isValid());
        qputenv("XDG_RUNTIME_DIR", m_run.path().toUtf8()); // never near a real session's files
    }

    void onlyAFreshSignatureCounts()
    {
        EVP_PKEY *key = EVP_EC_gen("P-256");
        EVP_PKEY *other = EVP_EC_gen("P-256");
        const QByteArray pub = publicKey(key);
        const auto answer = [&](EVP_PKEY *with, const QByteArray &challenge, const QSslCertificate &phone) {
            return sign(with, ScreenAuth::message(challenge, m_laptop.certificate, phone));
        };
        ScreenAuth auth;
        const auto check = [&](const QByteArray &signature) {
            return auth.check(pub, signature, m_laptop.certificate, m_phone.certificate);
        };

        QVERIFY(!check(answer(key, {}, m_phone.certificate))); // never asked

        const QByteArray first = auth.newChallenge();
        QCOMPARE(first.size(), 32);
        const QByteArray good = answer(key, first, m_phone.certificate);
        QVERIFY(check(good));
        QVERIFY(!check(good)); // used

        QVERIFY(auth.newChallenge() != first);
        QVERIFY(!check(good)); // an old answer to a new challenge

        QVERIFY(!check(answer(other, auth.newChallenge(), m_phone.certificate)));
        QVERIFY(!check(answer(key, auth.newChallenge(), m_stranger.certificate))); // meant for another pair
        QVERIFY(!check(sign(key, auth.newChallenge()))); // only the challenge, without what it is for
        QVERIFY(!check({}));

        // A wrong try uses the challenge up as well
        const QByteArray guessed = auth.newChallenge();
        QVERIFY(!check(QByteArrayLiteral("nonsense")));
        QVERIFY(!check(answer(key, guessed, m_phone.certificate)));

        const QByteArray late = auth.newChallenge(20);
        QTest::qWait(40);
        QVERIFY(!check(answer(key, late, m_phone.certificate)));

        QVERIFY(ScreenAuth::isKey(pub));
        QVERIFY(!ScreenAuth::isKey({}));
        QVERIFY(!ScreenAuth::isKey(pub + 'x'));
        EVP_PKEY *rsa = EVP_RSA_gen(2048);
        EVP_PKEY *larger = EVP_EC_gen("P-384");
        QVERIFY(!ScreenAuth::isKey(publicKey(rsa)));
        QVERIFY(!ScreenAuth::isKey(publicKey(larger)));
        for (EVP_PKEY *used : {key, other, rsa, larger}) {
            EVP_PKEY_free(used);
        }
    }

    void gateLetsThePhoneInOnce()
    {
        ScreenGate gate(m_laptop.certificate, m_laptop.key, m_phone.certificate);
        QSignalSpy entered(&gate, &ScreenGate::entered);
        QVERIFY(gate.open(m_here, m_here));
        const quint16 port = gate.serverPort();
        QVERIFY(port >= ScreenGate::FIRST_PORT && port <= ScreenGate::LAST_PORT);
        QCOMPARE(gate.serverAddress(), m_here); // not on every network

        QSslSocket phone;
        QVERIFY(enter(phone, m_phone, port));
        QCOMPARE(entered.size(), 1);
        QVERIFY(!gate.isListening());
        QSslSocket second;
        QVERIFY(!enter(second, m_phone, port));
        delete entered[0][0].value<QSslSocket *>();
    }

    void gateRefusesEveryoneElse_data()
    {
        QTest::addColumn<int>("who");
        QTest::addColumn<QSsl::SslProtocol>("protocol");
        QTest::newRow("no certificate") << 0 << QSsl::TlsV1_3OrLater;
        QTest::newRow("another device") << 1 << QSsl::TlsV1_3OrLater;
        QTest::newRow("old TLS") << 2 << QSsl::TlsV1_2;
    }

    void gateRefusesEveryoneElse()
    {
        QFETCH(int, who);
        QFETCH(QSsl::SslProtocol, protocol);
        ScreenGate gate(m_laptop.certificate, m_laptop.key, m_phone.certificate);
        QSignalSpy entered(&gate, &ScreenGate::entered);
        QSignalSpy refused(&gate, &ScreenGate::refused);
        QSignalSpy gaveUp(&gate, &ScreenGate::gaveUp);
        QVERIFY(gate.open(m_here, m_here));
        const quint16 port = gate.serverPort();
        for (int i = 1; i <= ScreenGate::TRIES; i++) {
            QVERIFY(gate.isListening());
            QSslSocket socket;
            QVERIFY(!enter(socket, who == 0 ? Identity{QSslKey(), QSslCertificate()} : who == 1 ? m_stranger : m_phone, port, protocol));
            QTRY_COMPARE(refused.size(), i);
        }
        QCOMPARE(gaveUp.size(), 1);
        QVERIFY(!gate.isListening());
        QSslSocket phone;
        QVERIFY(!enter(phone, m_phone, port)); // too late, even for the right one
        QCOMPARE(entered.size(), 0);
    }

    /** Someone else on the Wi-Fi gets nowhere, and cannot shut the phone out by trying either */
    void gateIgnoresOtherAddresses()
    {
        ScreenGate gate(m_laptop.certificate, m_laptop.key, m_phone.certificate);
        QSignalSpy entered(&gate, &ScreenGate::entered);
        QVERIFY(gate.open(m_here, QHostAddress(QStringLiteral("127.0.0.2"))));
        for (int i = 0; i < 2 * ScreenGate::TRIES; i++) {
            QSslSocket socket;
            QVERIFY(!enter(socket, m_phone, gate.serverPort()));
        }
        QVERIFY(gate.isListening());
        QTcpSocket phone;
        phone.bind(QHostAddress(QStringLiteral("127.0.0.2")));
        phone.connectToHost(m_here, gate.serverPort());
        QVERIFY(phone.waitForConnected(1000));
        QTest::qWait(100);
        QCOMPARE(phone.state(), QAbstractSocket::ConnectedState);
        QCOMPARE(entered.size(), 0);
    }

    void gateClosesByItself()
    {
        ScreenGate gate(m_laptop.certificate, m_laptop.key, m_phone.certificate);
        QSignalSpy gaveUp(&gate, &ScreenGate::gaveUp);
        QVERIFY(gate.open(m_here, m_here, 50));
        QTRY_COMPARE(gaveUp.size(), 1);
        QVERIFY(!gate.isListening());
    }

    void gateFindsAFreePort()
    {
        QTcpServer taken;
        QVERIFY(taken.listen(m_here, ScreenGate::FIRST_PORT) || taken.serverError() == QAbstractSocket::AddressInUseError);
        ScreenGate gate(m_laptop.certificate, m_laptop.key, m_phone.certificate);
        QVERIFY(gate.open(m_here, m_here));
        QVERIFY(gate.serverPort() > ScreenGate::FIRST_PORT);
    }

    void sessionFromStartToEnd()
    {
        auto session = new ScreenSession(QStringLiteral(SCREEN_HELPER), setup("echo"));
        QSignalSpy opened(session, &ScreenSession::opened);
        QSignalSpy live(session, &ScreenSession::liveChanged);
        QSignalSpy ended(session, &ScreenSession::ended);
        QCOMPARE(ScreenSession::current(), session);
        session->start(m_here, m_here);
        QTRY_COMPARE_WITH_TIMEOUT(opened.size(), 1, 6000);
        const auto door = opened[0][0].value<ScreenSession::Door>();
        QCOMPARE(door.fingerprint.size(), 64);

        // The server itself cannot be reached from here, only through the gate
        QTcpSocket direct;
        direct.connectToHost(m_here, 3389);
        QVERIFY(!direct.waitForConnected(500));

        QSslSocket phone;
        QVERIFY(enter(phone, m_phone, door.port));
        QCOMPARE(phone.peerCertificate(), m_laptop.certificate);
        const auto hello = greeting(phone);
        QCOMPARE(QString::fromLatin1(hello[0]), door.password);
        const qint64 server = hello[1].toLongLong();
        QVERIFY(isAlive(server));
        QTRY_COMPARE(live.size(), 1);

        // Much more than any buffer on the way
        const QByteArray much(5 * 1024 * 1024, 'x');
        QByteArray back;
        phone.write(much);
        QVERIFY(QTest::qWaitFor([&] { back += phone.readAll(); return back.size() >= much.size(); }, 20000));
        QCOMPARE(back, much);

        // Dropped, and back again
        phone.abort();
        QTRY_COMPARE_WITH_TIMEOUT(live.size(), 2, 3000);
        QSslSocket uninvited;
        QVERIFY(!enter(uninvited, m_phone, door.port)); // not before it asked over the paired link
        session->reopen(m_here, m_here);
        QTRY_COMPARE_WITH_TIMEOUT(opened.size(), 2, 3000);
        QSslSocket again;
        QVERIFY(enter(again, m_phone, opened[1][0].value<ScreenSession::Door>().port));
        QCOMPARE(greeting(again)[1].toLongLong(), server);

        session->end(QStringLiteral("stopped"));
        QCOMPARE(ended.size(), 1);
        QCOMPARE(ended[0][0].toString(), QStringLiteral("stopped"));
        QVERIFY(!ScreenSession::current());
        QVERIFY(!isAlive(server));
        QTRY_VERIFY(again.state() == QAbstractSocket::UnconnectedState);
        QVERIFY(QDir(m_run.path()).entryList({QStringLiteral("remote-it-up-*")}).isEmpty());
    }

    void sessionSurvivesOneCrash()
    {
        auto session = new ScreenSession(QStringLiteral(SCREEN_HELPER), setup("echo"));
        QSignalSpy opened(session, &ScreenSession::opened);
        QSignalSpy ended(session, &ScreenSession::ended);
        session->start(m_here, m_here);
        QTRY_COMPARE_WITH_TIMEOUT(opened.size(), 1, 6000);
        QStringList passwords;
        for (int i = 0; i < 2; i++) {
            QTRY_COMPARE_WITH_TIMEOUT(opened.size(), i + 1, 6000);
            const auto door = opened[i][0].value<ScreenSession::Door>();
            passwords << door.password;
            QSslSocket phone;
            QVERIFY(enter(phone, m_phone, door.port));
            greeting(phone);
            phone.write("crash");
            QTRY_VERIFY(phone.state() == QAbstractSocket::UnconnectedState);
        }
        QVERIFY(passwords[0] != passwords[1]);
        QTRY_COMPARE_WITH_TIMEOUT(ended.size(), 1, 3000);
        QCOMPARE(ended[0][0].toString(), QStringLiteral("server-failed"));
    }

    void sessionSaysWhatWentWrong_data()
    {
        QTest::addColumn<QString>("program");
        QTest::addColumn<QString>("helper");
        QTest::newRow("no such server") << QStringLiteral("/does/not/exist") << QStringLiteral(SCREEN_HELPER);
        QTest::newRow("server ends at once") << QStringLiteral("/usr/bin/true") << QStringLiteral(SCREEN_HELPER);
        QTest::newRow("server never listens") << QString() << QStringLiteral(SCREEN_HELPER);
        QTest::newRow("no helper") << QString() << QStringLiteral("/does/not/exist");
    }

    void sessionSaysWhatWentWrong()
    {
        QFETCH(QString, program);
        QFETCH(QString, helper);
        auto wrong = setup("deaf");
        if (!program.isEmpty()) {
            wrong.server = {program};
        }
        auto session = new ScreenSession(helper, wrong);
        QSignalSpy ended(session, &ScreenSession::ended);
        session->start(m_here, m_here);
        QTRY_COMPARE_WITH_TIMEOUT(ended.size(), 1, 7000);
        QCOMPARE(ended[0][0].toString(), QStringLiteral("server-failed"));
        QVERIFY(!ScreenSession::current());
    }

    /** However the helper dies, the server must not stay behind */
    void nothingStaysBehind()
    {
        auto session = new ScreenSession(QStringLiteral(SCREEN_HELPER), setup("echo"));
        QSignalSpy opened(session, &ScreenSession::opened);
        QSignalSpy ended(session, &ScreenSession::ended);
        session->start(m_here, m_here);
        QTRY_COMPARE_WITH_TIMEOUT(opened.size(), 1, 6000);
        QSslSocket phone;
        QVERIFY(enter(phone, m_phone, opened[0][0].value<ScreenSession::Door>().port));
        const qint64 server = greeting(phone)[1].toLongLong();
        QVERIFY(isAlive(server));
        const auto helper = session->findChild<QProcess *>();
        ::kill(static_cast<pid_t>(helper->processId()), SIGKILL);
        QTRY_COMPARE_WITH_TIMEOUT(ended.size(), 1, 3000);
        QTRY_VERIFY_WITH_TIMEOUT(!isAlive(server), 3000);
    }

    void staysOnTheDesktopsGraphicsChip_data()
    {
        QTest::addColumn<QByteArray>("vendor");
        QTest::addColumn<QString>("vulkan");
        QTest::newRow("intel") << QByteArray("0x8086") << QStringLiteral("intel_icd.json");
        QTest::newRow("amd") << QByteArray("0x1002") << QStringLiteral("radeon_icd.json");
        QTest::newRow("nvidia") << QByteArray("0x10de") << QString();
    }

    void staysOnTheDesktopsGraphicsChip()
    {
        QFETCH(QByteArray, vendor);
        QFETCH(QString, vulkan);
        QTemporaryDir root;
        const auto write = [&](const QString &path, const QByteArray &text) {
            QFile file(root.filePath(path));
            QDir().mkpath(QFileInfo(file).path());
            QVERIFY(file.open(QIODevice::WriteOnly));
            file.write(text);
        };
        write(QStringLiteral("sys/class/drm/card0/device/vendor"), "0x10de\n");
        write(QStringLiteral("sys/class/drm/card0/device/boot_vga"), "0\n");
        write(QStringLiteral("sys/class/drm/card1/device/vendor"), vendor + '\n');
        write(QStringLiteral("sys/class/drm/card1/device/boot_vga"), "1\n");
        write(QStringLiteral("usr/share/glvnd/egl_vendor.d/50_mesa.json"), "{}");
        for (const char *name : {"intel_icd.json", "nvidia_icd.json", "radeon_icd.json"}) {
            write(QStringLiteral("usr/share/vulkan/icd.d/") + QLatin1String(name), "{}");
        }
        QProcessEnvironment environment;
        ScreenServer::chooseGraphics(environment, root.filePath(QStringLiteral("sys")), root.filePath(QStringLiteral("usr")));
        QCOMPARE(environment.isEmpty(), vulkan.isEmpty());
        QCOMPARE(environment.contains(QStringLiteral("CUDA_VISIBLE_DEVICES")), !vulkan.isEmpty());
        QCOMPARE(environment.value(QStringLiteral("VK_DRIVER_FILES")).section(QLatin1Char('/'), -1), vulkan);
        QVERIFY(!environment.contains(QStringLiteral("LIBVA_DRIVER_NAME"))); // that driver is not there
    }
};

int main(int argc, char **argv)
{
    QCoreApplication app(argc, argv);
    if (argc == 3 && qstrcmp(argv[1], "--server") == 0) {
        return runServer(argv[2]);
    }
    LaptopScreenTest test;
    return QTest::qExec(&test, argc, argv);
}

#include "laptopscreentest.moc"
