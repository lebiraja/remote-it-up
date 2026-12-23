/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "backends/bluetooth/walkawaylock.h"

#include <QDBusConnection>
#include <QDBusVariant>
#include <QDBusVirtualObject>
#include <QProcess>
#include <QSignalSpy>
#include <QTest>

static const int GRACE_MS = 300;

/** Stands in for logind */
class FakeSession : public QDBusVirtualObject
{
public:
    bool locked = false;
    int lockCalls = 0;

    QString introspect(const QString &) const override
    {
        return {};
    }
    bool handleMessage(const QDBusMessage &message, const QDBusConnection &connection) override
    {
        if (message.member() == QLatin1String("Lock")) {
            lockCalls++;
            connection.send(message.createReply());
        } else {
            connection.send(message.createReply(QVariant::fromValue(QDBusVariant(locked))));
        }
        return true;
    }
};

/** Runs on a private bus: never locks the real session. */
class WalkAwayLockTest : public QObject
{
    Q_OBJECT

private Q_SLOTS:
    void initTestCase()
    {
        m_bus.start(QStringLiteral("dbus-daemon"), {QStringLiteral("--session"), QStringLiteral("--nofork"), QStringLiteral("--print-address")});
        QVERIFY(m_bus.waitForReadyRead());
        const QByteArray address = m_bus.readLine().trimmed();
        qputenv("DBUS_SYSTEM_BUS_ADDRESS", address);
        auto fake = QDBusConnection::connectToBus(QString::fromLatin1(address), QStringLiteral("fake"));
        QVERIFY(fake.registerService(QStringLiteral("org.bluez")));
        QVERIFY(fake.registerService(QStringLiteral("org.freedesktop.login1")));
        QVERIFY(fake.registerVirtualObject(QStringLiteral("/org/freedesktop/login1/session/auto"), &m_session));
    }

    void init()
    {
        m_session.locked = false;
        m_session.lockCalls = 0;
    }

    void locks_data()
    {
        QTest::addColumn<QString>("device");
        QTest::addColumn<QString>("reason");
        QTest::addColumn<bool>("alreadyLocked");
        QTest::addColumn<int>("expected");
        QTest::newRow("walked away") << "dev_00_11_22_33_44_55" << "Timeout" << false << 1;
        QTest::newRow("phone turned off Bluetooth") << "dev_00_11_22_33_44_55" << "Remote" << false << 0;
        QTest::newRow("laptop turned off Bluetooth") << "dev_00_11_22_33_44_55" << "Local" << false << 0;
        QTest::newRow("laptop went to sleep") << "dev_00_11_22_33_44_55" << "Suspend" << false << 0;
        QTest::newRow("headphones out of range") << "dev_66_77_88_99_AA_BB" << "Timeout" << false << 0;
        QTest::newRow("already locked") << "dev_00_11_22_33_44_55" << "Timeout" << true << 0;
    }

    void locks()
    {
        QFETCH(QString, device);
        QFETCH(QString, reason);
        QFETCH(bool, alreadyLocked);
        QFETCH(int, expected);
        m_session.locked = alreadyLocked;
        WalkAwayLock lock(GRACE_MS);
        lock.phoneConnected(QBluetoothAddress(QStringLiteral("00:11:22:33:44:55")));
        leave(device, reason);
        QTest::qWait(GRACE_MS * 3);
        QCOMPARE(m_session.lockCalls, expected);
    }

    void comingBackCallsItOff()
    {
        const QBluetoothAddress phone(QStringLiteral("00:11:22:33:44:55"));
        WalkAwayLock lock(GRACE_MS);
        QSignalSpy warned(&lock, &WalkAwayLock::aboutToLock);
        lock.phoneConnected(phone);
        leave(QStringLiteral("dev_00_11_22_33_44_55"), QStringLiteral("Timeout"));
        QVERIFY(warned.wait(GRACE_MS));
        lock.phoneConnected(phone);
        QTest::qWait(GRACE_MS * 2);
        QCOMPARE(m_session.lockCalls, 0);
    }

    void returningAsksOnce()
    {
        const QBluetoothAddress phone(QStringLiteral("00:11:22:33:44:55"));
        WalkAwayLock lock(GRACE_MS);
        QSignalSpy returned(&lock, &WalkAwayLock::phoneReturned);
        lock.phoneConnected(phone);
        lock.phoneConnected(QBluetoothAddress(QStringLiteral("66:77:88:99:AA:BB")));
        QVERIFY(!lock.isExpectingPhone());
        leave(QStringLiteral("dev_00_11_22_33_44_55"), QStringLiteral("Timeout"));
        QTRY_COMPARE(m_session.lockCalls, 1);
        QVERIFY(lock.isExpectingPhone());
        lock.phoneConnected(QBluetoothAddress(QStringLiteral("66:77:88:99:AA:BB")));
        QCOMPARE(returned.count(), 0); // someone else's phone
        lock.phoneConnected(phone);
        QCOMPARE(returned.count(), 1);
        QVERIFY(!lock.isExpectingPhone());
        lock.phoneConnected(phone);
        QCOMPARE(returned.count(), 1);
    }

    void noQuestionWithoutAWalkAwayLock()
    {
        const QBluetoothAddress phone(QStringLiteral("00:11:22:33:44:55"));
        WalkAwayLock lock(GRACE_MS);
        QSignalSpy returned(&lock, &WalkAwayLock::phoneReturned);
        lock.phoneConnected(phone);
        m_session.locked = true; // locked by hand before leaving
        leave(QStringLiteral("dev_00_11_22_33_44_55"), QStringLiteral("Timeout"));
        QTest::qWait(GRACE_MS * 2);
        lock.phoneConnected(phone);
        QCOMPARE(returned.count(), 0);
    }

    void cleanupTestCase()
    {
        m_bus.kill();
        m_bus.waitForFinished();
    }

private:
    void leave(const QString &device, const QString &reason)
    {
        auto signal = QDBusMessage::createSignal(QStringLiteral("/org/bluez/hci0/") + device, QStringLiteral("org.bluez.Device1"), QStringLiteral("Disconnected"));
        signal << QString(QStringLiteral("org.bluez.Reason.") + reason) << QString();
        QVERIFY(QDBusConnection(QStringLiteral("fake")).send(signal));
    }

    QProcess m_bus;
    FakeSession m_session;
};

QTEST_GUILESS_MAIN(WalkAwayLockTest)
#include "walkawaylocktest.moc"
