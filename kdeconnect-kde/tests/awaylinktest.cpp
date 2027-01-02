/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include <QJsonDocument>
#include <QJsonObject>
#include <QLocalSocket>
#include <QSignalSpy>
#include <QStandardPaths>
#include <QTemporaryDir>
#include <QTest>

#include <openssl/evp.h>
#include <openssl/x509.h>

#include "core/backends/away/awaydevicelink.h"
#include "core/backends/away/awaylinkprovider.h"
#include "core/backends/away/awayrules.h"
#include "core/backends/away/laptopstate.h"
#include "core/device.h"
#include "core/kdeconnectconfig.h"
#include "core/phoneauth.h"
#include "core/sslhelper.h"
#include "testdaemon.h"

using namespace Qt::StringLiterals;

static const QString PHONE = u"0123456789abcdef0123456789abcdef"_s;

static QByteArray publicKey(EVP_PKEY *key)
{
    unsigned char *der = nullptr;
    const int size = i2d_PUBKEY(key, &der);
    const QByteArray result(reinterpret_cast<char *>(der), size);
    OPENSSL_free(der);
    return result;
}

static QByteArray sign(EVP_PKEY *key, const QByteArray &data)
{
    EVP_MD_CTX *context = EVP_MD_CTX_new();
    size_t size = 256;
    QByteArray signature(size, 0);
    EVP_DigestSignInit(context, nullptr, EVP_sha256(), nullptr, key);
    EVP_DigestSign(context,
                   reinterpret_cast<unsigned char *>(signature.data()),
                   &size,
                   reinterpret_cast<const unsigned char *>(data.constData()),
                   data.size());
    EVP_MD_CTX_free(context);
    return signature.left(size);
}

/** Says that it is out of reach, or all features would be loaded and act on this desktop */
class Phone : public Device
{
public:
    using Device::Device;
    bool isReachable() const override
    {
        return false;
    }
};

/** The test plays the carrier, and through it the phone. The real carrier has its own tests. */
class AwayLinkTest : public QObject
{
    Q_OBJECT

    const QSslCertificate m_phoneCertificate = SslHelper::generateSelfSignedCertificate(SslHelper::generateEcPrivateKey(), PHONE);
    EVP_PKEY *const m_key = EVP_EC_gen("P-256");
    EVP_PKEY *const m_other = EVP_EC_gen("P-256");
    std::unique_ptr<TestDaemon> m_daemon;
    std::unique_ptr<AwayLinkProvider> m_provider;
    std::unique_ptr<QLocalSocket> m_control;
    std::unique_ptr<QLocalSocket> m_line;
    QList<NetworkPacket> m_heard; // by the phone

    static QDir folder()
    {
        return QDir(QStandardPaths::writableLocation(QStandardPaths::GenericConfigLocation) + u"/remote-it-up/away"_s);
    }
    static void write(const QString &name, const QByteArray &content)
    {
        QFile file(folder().filePath(name));
        QVERIFY(file.open(QIODevice::WriteOnly));
        file.write(content);
    }
    static QString path()
    {
        return QStandardPaths::writableLocation(QStandardPaths::RuntimeLocation) + u"/remote-it-up/away.sock"_s;
    }
    std::unique_ptr<QLocalSocket> join(const QByteArray &role)
    {
        auto socket = std::make_unique<QLocalSocket>();
        socket->connectToServer(path());
        if (socket->waitForConnected(1000)) {
            socket->write(role + '\n');
        }
        return socket;
    }
    void say(NetworkPacket np)
    {
        m_line->write(np.serialize());
    }
    void call(const QString &id = PHONE, bool returning = false)
    {
        m_heard.clear();
        m_line = join("{\"role\":\"link\",\"device\":\"" + PHONE.toLatin1() + "\"}");
        connect(m_line.get(), &QLocalSocket::readyRead, this, [this] {
            while (m_line->canReadLine()) {
                NetworkPacket np;
                if (NetworkPacket::unserialize(m_line->readLine(), &np)) {
                    m_heard << np;
                }
            }
        });
        NetworkPacket identity = DeviceInfo(id, QSslCertificate(), u"Phone"_s, DeviceType::Phone, 8, {u"kdeconnect.ping"_s, u"kdeconnect.sms.request"_s, u"kdeconnect.clipboard"_s}, {u"kdeconnect.battery"_s})
                .toIdentityPacket();
        identity.set(u"returning"_s, returning);
        say(identity);
    }
    QString state() const
    {
        for (auto np = m_heard.crbegin(); np != m_heard.crend(); ++np) {
            if (np->type() == "kdeconnect.remoteitup.away"_L1) {
                return np->get<QString>(u"state"_s);
            }
        }
        return QString();
    }
    void ask(const QVariantMap &what)
    {
        say(NetworkPacket(u"kdeconnect.remoteitup.away.request"_s, what));
    }
    QByteArray challenge()
    {
        m_heard.clear();
        ask({{u"action"_s, u"challenge"_s}});
        return QTest::qWaitFor([this] {
            return state() == "challenge"_L1;
        })
            ? QByteArray::fromBase64(m_heard.constLast().get<QString>(u"challenge"_s).toLatin1())
            : QByteArray();
    }
    void answer(const QByteArray &signature)
    {
        m_heard.clear();
        ask({{u"action"_s, u"sign"_s}, {u"signature"_s, QString::fromLatin1(signature.toBase64())}});
    }
    QByteArray message(const QByteArray &challenge, const QByteArray &purpose = "away") const
    {
        return PhoneAuth::message(purpose, challenge, KdeConnectConfig::instance().certificate(), m_phoneCertificate);
    }
    void open()
    {
        call();
        QTRY_COMPARE(state(), u"locked"_s);
        answer(sign(m_key, message(challenge())));
        QTRY_COMPARE(state(), u"open"_s);
        QTRY_VERIFY(m_provider->open());
    }
    Device *device() const
    {
        return m_daemon->getDevice(PHONE);
    }
    bool linked() const
    {
        return !device()->activeProviderNames().isEmpty();
    }
    QJsonObject nextOrder(const QString &what)
    {
        while (m_control->canReadLine() || m_control->waitForReadyRead(1000)) {
            const QJsonObject order = QJsonDocument::fromJson(m_control->readLine()).object();
            if (order.value(u"do"_s) == what) {
                return order;
            }
        }
        return {};
    }

    void setUp()
    {
        write(u"config.json"_s, R"({"host":"link.example.com","device":""})");
        write(u"laptop.pem"_s, "x");
        write(u"phone.pem"_s, "x");
        QVERIFY(m_provider->accept(PHONE, publicKey(m_key), "request"));
        m_provider->setEnabled(true);
        m_control = join(R"({"role":"control","v":1})");
        m_control->write("{\"ev\":\"state\",\"state\":\"waiting\"}\n");
        QTRY_COMPARE(m_provider->state(), u"waiting"_s);
    }

private Q_SLOTS:
    void initTestCase()
    {
        QStandardPaths::setTestModeEnabled(true);
        m_daemon = std::make_unique<TestDaemon>();
        KdeConnectConfig::instance().addTrustedDevice({PHONE, m_phoneCertificate, u"Phone"_s, DeviceType::Phone});
        m_daemon->addDevice(new Phone(m_daemon.get(), PHONE));
        QVERIFY(device());
    }

    void init()
    {
        folder().removeRecursively();
        folder().mkpath(u"."_s);
        m_provider = std::make_unique<AwayLinkProvider>(true);
        connect(m_provider.get(), &LinkProvider::connectionReceived, m_daemon.get(), [this](DeviceLink *link) {
            device()->addLink(link);
        });
        m_provider->onStart();
    }

    void cleanup()
    {
        m_line.reset();
        m_control.reset();
        m_provider->forget();
        m_provider.reset();
    }

    void nothingWithoutTheLaptopsConsent()
    {
        // Not even the command on this laptop was run
        QVERIFY(!m_provider->accept(PHONE, publicKey(m_key), "request"));
        write(u"config.json"_s, R"({"host":"link.example.com","device":")" + PHONE.toLatin1() + R"("})");
        write(u"laptop.pem"_s, "x");
        write(u"phone.pem"_s, "x");
        // Files alone are not enough
        QVERIFY(!m_provider->configured());
        m_provider->setEnabled(true);
        QVERIFY(!m_provider->enabled());
        QVERIFY(!QFile::exists(path()));
        // Only a proper key of a paired phone
        QVERIFY(!m_provider->accept(PHONE, "nonsense", "request"));
        QVERIFY(!m_provider->accept(u"another"_s, publicKey(m_key), "request"));
        QVERIFY(!m_provider->configured());
    }

    void socketIsOursAlone()
    {
        setUp();
        QCOMPARE(QFile::permissions(path()) & (QFile::ReadGroup | QFile::WriteGroup | QFile::ReadOther | QFile::WriteOther), QFile::Permissions());
        QCOMPARE(QFile::permissions(QFileInfo(path()).path()) & (QFile::ExeGroup | QFile::ExeOther | QFile::ReadOther), QFile::Permissions());
    }

    void nothingBeforeTheFingerprint()
    {
        setUp();
        QSignalSpy arrived(m_provider.get(), &LinkProvider::connectionReceived);
        call();
        QTRY_COMPARE(state(), u"locked"_s);
        say(NetworkPacket(u"kdeconnect.ping"_s));
        say(NetworkPacket(u"kdeconnect.remoteitup.files.request"_s, {{u"action"_s, u"roots"_s}}));
        const QByteArray first = challenge();
        QCOMPARE(first.size(), 32);
        QVERIFY(arrived.isEmpty());
        QVERIFY(!linked());
        QVERIFY(!m_provider->open());
    }

    void wrongAnswers()
    {
        setUp();
        call();
        QTRY_COMPARE(state(), u"locked"_s);
        // Another key
        answer(sign(m_other, message(challenge())));
        QTRY_COMPARE(state(), u"closed"_s);
        // The right key, but what it signed was for the laptop screen
        answer(sign(m_key, message(challenge(), "screen")));
        QTRY_COMPARE(state(), u"closed"_s);
        QVERIFY(!m_provider->open());
        // The third one ends it
        answer(sign(m_key, message(QByteArray(32, 'x'))));
        QTRY_COMPARE(m_line->state(), QLocalSocket::UnconnectedState);
        QVERIFY(!linked());
    }

    void hangingUpEndsThePermission_data()
    {
        QTest::addColumn<bool>("goodbyeFirst");
        QTest::newRow("goodbye, then the link ends") << true;
        QTest::newRow("the link ends, then the goodbye") << false;
    }
    void hangingUpEndsThePermission()
    {
        QFETCH(bool, goodbyeFirst);
        setUp();
        open();
        if (goodbyeFirst) {
            m_control->write("{\"ev\":\"bye\"}\n");
            QTRY_VERIFY(!m_provider->open());
        } else {
            m_line->disconnectFromServer();
            QTRY_VERIFY(!m_provider->open());
            m_control->write("{\"ev\":\"bye\"}\n");
            QTest::qWait(50);
        }
        call(PHONE, true);
        QTRY_COMPARE(state(), u"locked"_s);
        QVERIFY(!m_provider->open());
    }

    void aNewCallNeedsAFinger()
    {
        setUp();
        open();
        m_line->abort(); // no goodbye, for example as the app was ended
        QTRY_VERIFY(!m_provider->open());
        call(); // within the time in which it could return
        QTRY_COMPARE(state(), u"locked"_s);
        QVERIFY(!m_provider->open());
        answer(sign(m_key, message(challenge())));
        QTRY_VERIFY(m_provider->open());
    }

    void answersWorkOnce()
    {
        setUp();
        call();
        QTRY_COMPARE(state(), u"locked"_s);
        const QByteArray old = sign(m_key, message(challenge()));
        challenge(); // voids the first
        answer(old);
        QTRY_COMPARE(state(), u"closed"_s);
        QVERIFY(!m_provider->open());
    }

    void anotherDeviceIsTurnedAway()
    {
        setUp();
        call(u"ffffffffffffffffffffffffffffffff"_s);
        QTRY_COMPARE(m_line->state(), QLocalSocket::UnconnectedState);
        m_line = join(R"({"role":"link","device":"ffffffffffffffffffffffffffffffff"})");
        QTRY_COMPARE(m_line->state(), QLocalSocket::UnconnectedState);
    }

    void rulesAfterOpening()
    {
        setUp();
        open();
        QTRY_VERIFY(linked());
        auto link = m_provider->findChild<AwayDeviceLink *>();
        QVERIFY(link);
        QSignalSpy received(link, SIGNAL(receivedPacket(NetworkPacket)));
        say(NetworkPacket(u"kdeconnect.pair"_s, {{u"pair"_s, false}}));
        say(NetworkPacket(u"kdeconnect.runcommand.request"_s, {{u"key"_s, u"x"_s}}));
        say(NetworkPacket(u"kdeconnect.remoteitup.power.request"_s, {{u"action"_s, u"shutdown"_s}}));
        say(NetworkPacket(u"kdeconnect.share.request"_s, {{u"url"_s, u"https://example.com"_s}}));
        say(NetworkPacket(u"kdeconnect.share.request"_s, {{u"filename"_s, u"a"_s}, {u"open"_s, true}}));
        say(NetworkPacket(u"kdeconnect.remoteitup.away.request"_s, {{u"action"_s, u"enroll"_s}}));
        say(NetworkPacket(u"kdeconnect.something.new"_s));
        say(NetworkPacket(u"kdeconnect.battery"_s, {{u"currentCharge"_s, 50}}));
        QTRY_COMPARE(received.size(), 1);
        QCOMPARE(received[0][0].value<NetworkPacket>().type(), u"kdeconnect.battery"_s);
        QVERIFY(device()->isPaired());

        m_heard.clear();
        for (const QString &type : {u"kdeconnect.sms.request"_s, u"kdeconnect.clipboard"_s, u"kdeconnect.pair"_s}) {
            NetworkPacket np(type);
            QVERIFY(!link->sendPacket(np));
        }
        NetworkPacket np(u"kdeconnect.ping"_s);
        QVERIFY(device()->sendPacket(np));
        QTRY_COMPARE(m_heard.size(), 1);
        QCOMPARE(m_heard[0].type(), u"kdeconnect.ping"_s);
    }

    void portsOpenOnlyForWhatIsSent()
    {
        setUp();
        open();
        auto link = m_provider->findChild<AwayDeviceLink *>();
        NetworkPacket file(u"kdeconnect.remoteitup.files"_s, {{u"state"_s, u"file"_s}});
        file.setPayloadTransferInfo({{u"port"_s, 1740}});
        QVERIFY(link->sendPacket(file));
        QJsonObject order = nextOrder(u"announce"_s);
        QCOMPARE(order.value(u"port"_s).toInt(), 1740);
        QCOMPARE(order.value(u"kind"_s).toString(), u"bulk"_s);
        NetworkPacket screen(u"kdeconnect.remoteitup.screen"_s, {{u"state"_s, u"open"_s}, {u"port"_s, 40000}});
        QVERIFY(link->sendPacket(screen));
        order = nextOrder(u"announce"_s);
        QCOMPARE(order.value(u"port"_s).toInt(), 40000);
        QCOMPARE(order.value(u"kind"_s).toString(), u"live"_s);

        // A file from the phone: the carrier is asked for a way to it, and the order of the packets stays
        QSignalSpy received(link, SIGNAL(receivedPacket(NetworkPacket)));
        m_line->write("{\"id\":1,\"type\":\"kdeconnect.share.request\",\"body\":{\"filename\":\"a\"},\"payloadSize\":3,\"payloadTransferInfo\":{\"port\":1741}}\n");
        say(NetworkPacket(u"kdeconnect.ping"_s));
        QCoreApplication::processEvents(QEventLoop::AllEvents, 100);
        QTest::qWait(50);
        order = nextOrder(u"connect"_s);
        QCOMPARE(order.value(u"port"_s).toInt(), 1741);
        QVERIFY(received.isEmpty());
        m_control->write(QJsonDocument(QJsonObject{{u"ev"_s, u"port"_s}, {u"id"_s, order.value(u"id"_s)}, {u"local"_s, 9}}).toJson(QJsonDocument::Compact) + '\n');
        QTRY_COMPARE(received.size(), 2);
        QCOMPARE(received[0][0].value<NetworkPacket>().type(), u"kdeconnect.share.request"_s);
        QVERIFY(received[0][0].value<NetworkPacket>().payload());
    }

    void aShortLossNeedsNoNewFingerprint()
    {
        setUp();
        open();
        m_line->abort();
        QTRY_VERIFY(!m_provider->open());
        call(PHONE, true);
        QTRY_COMPARE(state(), u"open"_s);
        QTRY_VERIFY(m_provider->open());
        // But after hanging up it does
        m_provider->hangUp();
        QCOMPARE(nextOrder(u"bye"_s).value(u"why"_s).toString(), u"hung-up"_s);
        QVERIFY(!m_provider->open());
        call(PHONE, true);
        QTRY_COMPARE(state(), u"locked"_s);
    }

    void offMeansOff()
    {
        setUp();
        open();
        m_provider->setEnabled(false);
        QCOMPARE(m_provider->state(), u"off"_s);
        QTRY_COMPARE(m_line->state(), QLocalSocket::UnconnectedState);
        QTRY_VERIFY(!linked());
        QCOMPARE(nextOrder(u"bye"_s).value(u"why"_s).toString(), u"off"_s);
        QCOMPARE(join("{}")->state(), QLocalSocket::UnconnectedState);
    }

    void locksWhatItUnlocked_data()
    {
        QTest::addColumn<bool>("lockedBefore");
        QTest::newRow("it was locked before") << true;
        QTest::newRow("it was open already") << false;
    }
    void locksWhatItUnlocked()
    {
        QFETCH(bool, lockedBefore);
        setUp();
        LaptopState *laptop = m_provider->laptop();
        laptop->set([&](LaptopState &state) {
            state.isLocked = lockedBefore;
        });
        open();
        laptop->set([](LaptopState &state) {
            state.isLocked = false;
        });
        m_provider->hangUp();
        QCOMPARE(laptop->locked(), lockedBefore);
    }

    void everythingElseIsRefused()
    {
        const auto arrives = [](const QString &type, const QVariantMap &body = {}) {
            return AwayRules::mayArrive(NetworkPacket(type, body));
        };
        QVERIFY(arrives(u"kdeconnect.remoteitup.power.request"_s, {{u"action"_s, u"lock"_s}}));
        QVERIFY(!arrives(u"kdeconnect.remoteitup.power.request"_s, {{u"action"_s, u"suspend"_s}}));
        QVERIFY(!arrives(u"kdeconnect.remoteitup.power.request"_s));
        for (const QString &type : {u"kdeconnect.identity"_s,
                                    u"kdeconnect.pair"_s,
                                    u"kdeconnect.clipboard.connect"_s,
                                    u"kdeconnect.notification"_s,
                                    u"kdeconnect.sms.messages"_s,
                                    u"kdeconnect.telephony"_s,
                                    u"kdeconnect.contacts.response_vcards"_s,
                                    u"kdeconnect.sftp"_s,
                                    u"kdeconnect.digitizer"_s,
                                    u"kdeconnect.shareinputdevices.request"_s,
                                    u"kdeconnect.virtualmonitor.request"_s,
                                    QString()}) {
            QVERIFY2(!arrives(type), qPrintable(type));
        }
        QVERIFY(!AwayRules::mayLeave(NetworkPacket(u"kdeconnect.clipboard"_s)));
        QVERIFY(!AwayRules::mayLeave(NetworkPacket(u"kdeconnect.remoteitup.notes.request"_s, {{u"want"_s, u"audio"_s}})));
        QVERIFY(AwayRules::mayLeave(NetworkPacket(u"kdeconnect.remoteitup.notes.request"_s, {{u"want"_s, u"list"_s}})));
    }
};

int main(int argc, char *argv[])
{
    QTemporaryDir runtime;
    QFile::setPermissions(runtime.path(), QFile::ReadOwner | QFile::WriteOwner | QFile::ExeOwner);
    qputenv("XDG_RUNTIME_DIR", runtime.path().toUtf8());
    qputenv("HOME", runtime.path().toUtf8()); // nothing of the real pairing
    QCoreApplication app(argc, argv);
    AwayLinkTest test;
    return QTest::qExec(&test, argc, argv);
}

#include "awaylinktest.moc"
