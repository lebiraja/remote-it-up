/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "../plugins/laptopscreen/screenauth.h"
#include "core/backends/lan/landevicelink.h"
#include "core/backends/lan/lanlinkprovider.h"
#include "core/kdeconnectconfig.h"
#include "core/kdeconnectplugin.h"
#include "core/pluginloader.h"
#include "core/sslhelper.h"
#include "testdevice.h"

#include <QDBusConnection>
#include <QDBusMessage>
#include <QDir>
#include <QGuiApplication>
#include <QProcess>
#include <QSignalSpy>
#include <QSslSocket>
#include <QStandardPaths>
#include <QTcpServer>
#include <QTemporaryDir>
#include <QTest>

#include <openssl/evp.h>
#include <openssl/x509.h>

using namespace Qt::StringLiterals;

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

/** Stands in for gnome-remote-desktop, only as far as listening goes. */
static int runServer()
{
    QTcpServer server;
    server.listen(QHostAddress::Any, 3389);
    return QCoreApplication::exec();
}

/** Stands in for the desktop's notifications, so that the buttons can be pressed. */
class Notifications : public QObject
{
    Q_OBJECT
    Q_CLASSINFO("D-Bus Interface", "org.freedesktop.Notifications")

public:
    struct Shown {
        uint id = 0;
        QStringList actions; // key, label, key, label
    };
    QList<Shown> shown;

    void press(const QString &label)
    {
        const Shown &last = shown.constLast();
        const int at = last.actions.indexOf(label);
        QVERIFY(at > 0);
        Q_EMIT ActionInvoked(last.id, last.actions[at - 1]);
    }

    void dismiss()
    {
        Q_EMIT NotificationClosed(shown.constLast().id, 2);
    }

public Q_SLOTS:
    uint Notify(const QString &, uint, const QString &, const QString &, const QString &, const QStringList &actions, const QVariantMap &, int)
    {
        shown.append({uint(shown.size() + 1), actions});
        return shown.constLast().id;
    }
    void CloseNotification(uint id)
    {
        Q_EMIT NotificationClosed(id, 3);
    }
    QStringList GetCapabilities()
    {
        return {u"actions"_s, u"body"_s, u"persistence"_s};
    }
    QString GetServerInformation(QString &vendor, QString &version, QString &spec)
    {
        vendor = u"test"_s;
        version = u"1"_s;
        spec = u"1.2"_s;
        return u"test"_s;
    }

Q_SIGNALS:
    void ActionInvoked(uint id, const QString &key);
    void NotificationClosed(uint id, uint reason);
};

/** Keeps every packet, not only the last one */
class Phone : public TestDevice
{
    Q_OBJECT
public:
    using TestDevice::TestDevice;
    bool sendPacket(NetworkPacket &np) override
    {
        sent << np.body();
        return true;
    }
    QList<QVariantMap> sent;

    // Out of reach while the link is added, or every other plugin would be loaded for it too
    bool reachable = false;
    bool isReachable() const override
    {
        return reachable;
    }
};

/** The real plugin with a phone that answers by hand */
class LaptopScreenPluginTest : public QObject
{
    Q_OBJECT

    Notifications *const m_notifications;
    const QString m_dir;
    const QSslKey m_phoneKey = SslHelper::generateEcPrivateKey();
    const QSslCertificate m_phoneCertificate = SslHelper::generateSelfSignedCertificate(m_phoneKey, u"phone"_s);
    EVP_PKEY *const m_key = EVP_EC_gen("P-256");
    EVP_PKEY *const m_other = EVP_EC_gen("P-256");
    std::unique_ptr<LanLinkProvider> m_provider;
    std::unique_ptr<QTcpServer> m_wifi;
    std::unique_ptr<Phone> m_phone;
    KdeConnectPlugin *m_plugin = nullptr;

    void receive(const QString &action, const QVariantMap &fields = {})
    {
        NetworkPacket np(u"kdeconnect.remoteitup.screen.request"_s, fields);
        np.set(u"action"_s, action);
        m_plugin->receivePacket(np);
    }
    void start(const QByteArray &key)
    {
        receive(u"start"_s, {{u"key"_s, QString::fromLatin1(key.toBase64())}});
    }
    QString last(const QString &field) const
    {
        return m_phone->sent.isEmpty() ? QString() : m_phone->sent.constLast().value(field).toString();
    }
    /** "ended/declined", "challenge", ... */
    QString state() const
    {
        const QString reason = last(u"reason"_s);
        return reason.isEmpty() ? last(u"state"_s) : last(u"state"_s) + u'/' + reason;
    }
    int count(const QString &state) const
    {
        return std::count_if(m_phone->sent.cbegin(), m_phone->sent.cend(), [&](const QVariantMap &body) {
            return body.value(u"state"_s).toString() == state;
        });
    }
    /** The answer to the challenge that came last */
    QString answerWith(EVP_PKEY *key) const
    {
        const QByteArray challenge = QByteArray::fromBase64(last(u"challenge"_s).toLatin1());
        const QByteArray message = ScreenAuth::message(challenge, KdeConnectConfig::instance().certificate(), m_phoneCertificate);
        return QString::fromLatin1(sign(key, message).toBase64());
    }
    void signIn(const QString &signature)
    {
        receive(u"sign"_s, {{u"signature"_s, signature}});
    }
    /** Up to the question about an unknown key */
    void askToBeLetIn()
    {
        const int before = m_notifications->shown.size();
        start(publicKey(m_key));
        signIn(answerWith(m_key));
        QCOMPARE(state(), u"question"_s);
        QTRY_COMPARE(m_notifications->shown.size(), before + 1);
    }
    bool active() const
    {
        return m_plugin->property("active").toBool();
    }
    bool allowed() const
    {
        return m_plugin->property("allowed").toBool();
    }
    QByteArray storedKey() const
    {
        return QByteArray::fromBase64(KdeConnectConfig::instance().getDeviceProperty(m_phone->id(), u"laptopScreenKey"_s).toLatin1());
    }

public:
    LaptopScreenPluginTest(Notifications *notifications, const QString &dir)
        : m_notifications(notifications)
        , m_dir(dir)
    {
    }

    ~LaptopScreenPluginTest() override
    {
        EVP_PKEY_free(m_key);
        EVP_PKEY_free(m_other);
    }

private Q_SLOTS:
    void initTestCase()
    {
        QVERIFY(!KdeConnectConfig::instance().certificate().isNull());
        QVERIFY(QStandardPaths::writableLocation(QStandardPaths::GenericConfigLocation).startsWith(m_dir));
        m_provider = std::make_unique<LanLinkProvider>(false, true);
    }

    void init()
    {
        qputenv("XDG_CURRENT_DESKTOP", "ubuntu:GNOME");
        qputenv("REMOTEITUP_SCREEN_SERVER", QFile::encodeName(m_dir + u"/server"_s));
        m_notifications->shown.clear();

        static int number = 0; // the accepted key is kept for each phone
        const QString id = u"0000000000000000000000000000000%1"_s.arg(++number);
        const DeviceInfo info(id, m_phoneCertificate, u"phone"_s, DeviceType::Phone, NetworkPacket::s_protocolVersion);
        KdeConnectConfig::instance().addTrustedDevice(info);
        m_phone = std::make_unique<Phone>(nullptr, id);

        // A link over "Wi-Fi", which is where the plugin learns the phone's address
        m_wifi = std::make_unique<QTcpServer>();
        QVERIFY(m_wifi->listen(QHostAddress::LocalHost));
        auto socket = new QSslSocket;
        socket->connectToHost(QHostAddress(QHostAddress::LocalHost), m_wifi->serverPort());
        QVERIFY(socket->waitForConnected(1000));
        m_phone->addLink(new LanDeviceLink(info, m_provider.get(), socket));
        m_phone->reachable = true;

        m_plugin = PluginLoader::instance()->instantiatePluginForDevice(u"kdeconnect_laptopscreen"_s, m_phone.get());
        QVERIFY(m_plugin);
    }

    void cleanup()
    {
        delete m_plugin;
        m_phone.reset();
        QCoreApplication::sendPostedEvents(nullptr, QEvent::DeferredDelete);
        QTest::qWait(100); // what is still on the bus must not count for the next test
    }

    void startAnswersWithAFreshChallengeEachTime()
    {
        start(publicKey(m_key));
        QCOMPARE(state(), u"challenge"_s);
        const QString first = last(u"challenge"_s);
        QCOMPARE(QByteArray::fromBase64(first.toLatin1()).size(), 32);
        start(publicKey(m_key));
        QCOMPARE(state(), u"challenge"_s);
        QVERIFY(last(u"challenge"_s) != first);
        QVERIFY(!active());
    }

    void aBadKeyNeverLeadsToASession_data()
    {
        QTest::addColumn<QVariantMap>("fields");
        QTest::newRow("no key") << QVariantMap{};
        QTest::newRow("empty") << QVariantMap{{u"key"_s, QString()}};
        QTest::newRow("not a key") << QVariantMap{{u"key"_s, u"bm9uc2Vuc2U="_s}};
        QTest::newRow("cut short") << QVariantMap{{u"key"_s, QString::fromLatin1(publicKey(m_key).chopped(1).toBase64())}};
    }

    void aBadKeyNeverLeadsToASession()
    {
        QFETCH(QVariantMap, fields);
        receive(u"start"_s, fields);
        QCOMPARE(state(), u"ended/bad-signature"_s);
        signIn(answerWith(m_key));
        QCOMPARE(state(), u"ended/bad-signature"_s);
        QVERIFY(!active());
        QCOMPARE(count(u"question"_s), 0);
    }

    void signWithoutStartIsRefused()
    {
        signIn(answerWith(m_key));
        QCOMPARE(state(), u"ended/bad-signature"_s);
        QVERIFY(!active());
        QCOMPARE(count(u"question"_s), 0);
    }

    void aBadSignatureIsRefused_data()
    {
        QTest::addColumn<int>("what");
        QTest::newRow("missing") << 0;
        QTest::newRow("nonsense") << 1;
        QTest::newRow("another key") << 2;
    }

    void aBadSignatureIsRefused()
    {
        QFETCH(int, what);
        start(publicKey(m_key));
        const QString good = answerWith(m_key);
        signIn(what == 0 ? QString() : what == 1 ? u"bm9uc2Vuc2U="_s : answerWith(m_other));
        QCOMPARE(state(), u"ended/bad-signature"_s);
        signIn(good); // the challenge is used up
        QCOMPARE(state(), u"ended/bad-signature"_s);
        QVERIFY(!active());
        QVERIFY(storedKey().isEmpty());
        QCOMPARE(count(u"question"_s), 0);
    }

    void anUnknownKeyIsAskedAbout()
    {
        askToBeLetIn();
        QVERIFY(!active());
        QVERIFY(!allowed());
        QVERIFY(storedKey().isEmpty());
        QCOMPARE(count(u"open"_s), 0);
    }

    void sayingNoStoresNothing_data()
    {
        QTest::addColumn<bool>("button");
        QTest::newRow("do not allow") << true;
        QTest::newRow("closed") << false;
    }

    void sayingNoStoresNothing()
    {
        QFETCH(bool, button);
        askToBeLetIn();
        if (button) {
            m_notifications->press(u"Do not allow"_s);
        } else {
            m_notifications->dismiss();
        }
        QTRY_COMPARE(state(), u"ended/declined"_s);
        QVERIFY(storedKey().isEmpty());
        QVERIFY(!active());
        QCOMPARE(count(u"open"_s), 0);
    }

    void aSignatureWorksOnlyOnce()
    {
        start(publicKey(m_key));
        const QString signature = answerWith(m_key);
        signIn(signature);
        QTRY_COMPARE(m_notifications->shown.size(), 1);
        m_notifications->press(u"Do not allow"_s);
        QTRY_COMPARE(state(), u"ended/declined"_s);

        signIn(signature);
        QCOMPARE(state(), u"ended/bad-signature"_s);
        QCOMPARE(count(u"question"_s), 1);
        QVERIFY(!active());
    }

    void allowingKeepsTheKeyAndOpens()
    {
        QSignalSpy changed(m_plugin, SIGNAL(activeChanged()));
        askToBeLetIn();
        m_notifications->press(u"Allow"_s);
        QTRY_COMPARE_WITH_TIMEOUT(state(), u"open"_s, 6000);
        QCOMPARE(storedKey(), publicKey(m_key));
        QVERIFY(allowed());
        QVERIFY(active());
        QVERIFY(!changed.isEmpty());
        QVERIFY(!last(u"session"_s).isEmpty());
        QVERIFY(!last(u"password"_s).isEmpty());
    }

    void aKnownKeyIsNotAskedAboutAndForgetAsksAgain()
    {
        askToBeLetIn();
        m_notifications->press(u"Allow"_s);
        QTRY_VERIFY(active());
        receive(u"stop"_s);

        start(publicKey(m_key));
        signIn(answerWith(m_key));
        QVERIFY(active());
        QCOMPARE(count(u"question"_s), 1);

        QVERIFY(QMetaObject::invokeMethod(m_plugin, "forget"));
        QVERIFY(!active());
        QVERIFY(!allowed());
        QVERIFY(storedKey().isEmpty());
        start(publicKey(m_key));
        signIn(answerWith(m_key));
        QCOMPARE(state(), u"question"_s);
        QVERIFY(!active());
    }

    void anotherKeyThanTheKnownOneIsAskedAbout()
    {
        askToBeLetIn();
        m_notifications->press(u"Allow"_s);
        QTRY_VERIFY(active());
        receive(u"stop"_s);

        start(publicKey(m_other));
        signIn(answerWith(m_other));
        QCOMPARE(state(), u"question"_s);
        QVERIFY(!active());
        QCOMPARE(storedKey(), publicKey(m_key));
    }

    void reconnectNeedsTheSessionId()
    {
        receive(u"reconnect"_s, {{u"session"_s, u"guess"_s}});
        QCOMPARE(state(), u"ended/lost"_s);

        askToBeLetIn();
        m_notifications->press(u"Allow"_s);
        QTRY_COMPARE_WITH_TIMEOUT(count(u"open"_s), 1, 6000);
        const QString id = last(u"session"_s);
        for (const QString &wrong : {QString(), u"guess"_s, id.chopped(1)}) {
            receive(u"reconnect"_s, {{u"session"_s, wrong}});
            QCOMPARE(state(), u"ended/lost"_s);
        }
        QTest::qWait(200);
        QCOMPARE(count(u"open"_s), 1);

        receive(u"reconnect"_s, {{u"session"_s, id}});
        QTRY_COMPARE_WITH_TIMEOUT(count(u"open"_s), 2, 3000);
        QCOMPARE(last(u"session"_s), id);
    }

    void stoppingEndsTheSession_data()
    {
        QTest::addColumn<bool>("fromPhone");
        QTest::newRow("from the phone") << true;
        QTest::newRow("on the laptop") << false;
    }

    void stoppingEndsTheSession()
    {
        QFETCH(bool, fromPhone);
        askToBeLetIn();
        m_notifications->press(u"Allow"_s);
        QTRY_COMPARE_WITH_TIMEOUT(state(), u"open"_s, 6000);
        QSignalSpy changed(m_plugin, SIGNAL(activeChanged()));
        if (fromPhone) {
            receive(u"stop"_s);
        } else {
            QVERIFY(QMetaObject::invokeMethod(m_plugin, "stop"));
        }
        QCOMPARE(state(), u"ended/stopped"_s);
        QCOMPARE(changed.size(), 1);
        QVERIFY(!active());
        QVERIFY(allowed()); // stopping is not forgetting
    }

    void stopTakesTheQuestionBack()
    {
        askToBeLetIn();
        receive(u"stop"_s);
        m_notifications->press(u"Allow"_s); // too late
        QTest::qWait(200);
        QVERIFY(storedKey().isEmpty());
        QVERIFY(!active());
        QCOMPARE(count(u"open"_s), 0);
    }

    /** Only a key that has signed may be accepted, whatever arrives while the laptop asks */
    void allowingNeverKeepsAKeyThatHasNotSigned()
    {
        askToBeLetIn(); // signed with m_key
        start(publicKey(m_other)); // nothing signed with this one
        m_notifications->press(u"Allow"_s);
        QTest::qWait(500);
        QVERIFY(storedKey() != publicKey(m_other));
        QVERIFY(!active());
    }

    void onlyGnomeCanBeShown()
    {
        for (const char *desktop : {"", "KDE", "GNOME-Flashback:Unity"}) {
            qputenv("XDG_CURRENT_DESKTOP", desktop);
            start(publicKey(m_key));
            QCOMPARE(state(), u"ended/not-gnome"_s);
        }
        signIn(answerWith(m_key));
        QCOMPARE(state(), u"ended/bad-signature"_s);
        QVERIFY(!active());
    }

    void saysWhenTheServerIsMissing()
    {
        qunsetenv("REMOTEITUP_SCREEN_SERVER");
        if (!QStandardPaths::findExecutable(u"gnome-remote-desktop-daemon"_s, {u"/usr/lib"_s, u"/usr/libexec"_s, u"/usr/lib/gnome-remote-desktop"_s}).isEmpty()) {
            QSKIP("gnome-remote-desktop is installed here, and only its absence gives this answer");
        }
        start(publicKey(m_key));
        QCOMPARE(state(), u"ended/missing"_s);
        QVERIFY(!active());
    }
};

int main(int argc, char **argv)
{
    if (argc == 2 && qstrcmp(argv[1], "--server") == 0) {
        QCoreApplication app(argc, argv);
        return runServer();
    }

    // Everything private, before anything looks: never the real pairing, files or buses
    const QTemporaryDir dir;
    for (const char *name : {"HOME", "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME", "XDG_RUNTIME_DIR"}) {
        const QString path = dir.filePath(QString::fromLatin1(name));
        QDir().mkpath(path);
        QFile::setPermissions(path, QFileDevice::ReadOwner | QFileDevice::WriteOwner | QFileDevice::ExeOwner);
        qputenv(name, QFile::encodeName(path));
    }

    // A bus of our own that starts no services
    QFile config(dir.filePath(u"bus.conf"_s));
    if (!config.open(QIODevice::WriteOnly)) {
        return 1;
    }
    config.write("<busconfig><type>session</type><listen>unix:tmpdir=" + QFile::encodeName(dir.path())
                 + "</listen><policy context=\"default\"><allow send_destination=\"*\"/><allow own=\"*\"/><allow eavesdrop=\"true\"/></policy></busconfig>");
    config.close();
    QProcess bus;
    bus.start(u"dbus-daemon"_s, {u"--config-file="_s + config.fileName(), u"--nofork"_s, u"--print-address"_s});
    if (!bus.waitForStarted() || !bus.waitForReadyRead(5000)) {
        qCritical("no private D-Bus");
        return 1;
    }
    const QByteArray address = bus.readLine().trimmed();
    qputenv("DBUS_SESSION_BUS_ADDRESS", address);
    qputenv("DBUS_SYSTEM_BUS_ADDRESS", address); // no logind on it: not locked

    int result = 1;
    {
        QGuiApplication app(argc, argv);

        QDir().mkpath(dir.filePath(u"XDG_DATA_HOME/knotifications6"_s));
        QFile::copy(QStringLiteral(NOTIFYRC), dir.filePath(u"XDG_DATA_HOME/knotifications6/kdeconnect.notifyrc"_s));
        QFile server(dir.filePath(u"server"_s));
        if (!server.open(QIODevice::WriteOnly)) {
            return 1;
        }
        server.write("#!/bin/sh\nexec '" + QFile::encodeName(QCoreApplication::applicationFilePath()) + "' --server\n");
        server.setPermissions(QFileDevice::ReadOwner | QFileDevice::WriteOwner | QFileDevice::ExeOwner);
        server.close();

        Notifications notifications;
        QDBusConnection desktop = QDBusConnection::connectToBus(QString::fromLatin1(address), u"desktop"_s);
        desktop.registerObject(u"/org/freedesktop/Notifications"_s, &notifications, QDBusConnection::ExportAllSlots | QDBusConnection::ExportAllSignals);
        if (!desktop.registerService(u"org.freedesktop.Notifications"_s)) {
            return 1;
        }

        LaptopScreenPluginTest test(&notifications, dir.path());
        result = QTest::qExec(&test, argc, argv);
    }
    bus.terminate();
    bus.waitForFinished(2000);
    return result;
}

#include "laptopscreenplugintest.moc"
