/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "../plugins/notifications/notification.h"
#include "../plugins/sendnotifications/notificationslistener.h"
#include "core/kdeconnectplugin.h"
#include "core/pluginloader.h"
#include "testdaemon.h"
#include "testdevice.h"

#include <QBuffer>
#include <QImage>
#include <QSignalSpy>
#include <QTemporaryDir>
#include <QTest>

using namespace Qt::StringLiterals;

/** A download that has not brought anything yet */
class SlowDevice : public QIODevice
{
    Q_OBJECT
public:
    SlowDevice()
    {
        open(QIODevice::ReadOnly);
    }
    bool isSequential() const override
    {
        return true;
    }
    qint64 bytesAvailable() const override
    {
        return m_data.size() + QIODevice::bytesAvailable();
    }
    void arrive(const QByteArray &data)
    {
        m_data = data;
        m_done = true;
        Q_EMIT readyRead();
        Q_EMIT readChannelFinished();
    }

protected:
    qint64 readData(char *data, qint64 size) override
    {
        const qint64 count = qMin<qint64>(size, m_data.size());
        memcpy(data, m_data.constData(), count);
        m_data.remove(0, count);
        return count == 0 && m_done ? -1 : count;
    }
    qint64 writeData(const char *, qint64) override
    {
        return -1;
    }

private:
    QByteArray m_data;
    bool m_done = false;
};

class Listener : public NotificationsListener
{
public:
    using NotificationsListener::iconFromQImage;
    using NotificationsListener::NotificationsListener;
};

/** A notification must show up whatever happens to its picture */
class NotificationIconTest : public QObject
{
    Q_OBJECT

    QTemporaryDir m_home;
    std::unique_ptr<TestDaemon> m_daemon;
    std::unique_ptr<TestDevice> m_phone;
    int m_number = 0;
    QString m_hash;

    // silent, so that nothing pops up on the desktop that runs the test
    NetworkPacket packet(const QSharedPointer<QIODevice> &icon = {}, qint64 size = 0) const
    {
        NetworkPacket np(u"kdeconnect.notification"_s, {{u"id"_s, u"1"_s}, {u"title"_s, u"Hello"_s}, {u"silent"_s, true}, {u"payloadHash"_s, m_hash}});
        np.setPayload(icon, size);
        return np;
    }
    QString iconFile() const
    {
        return m_home.filePath(u"kdeconnect_tester/"_s + m_hash);
    }

private Q_SLOTS:
    void initTestCase()
    {
        QStandardPaths::setTestModeEnabled(true);
        qputenv("TMPDIR", m_home.path().toUtf8());
        qputenv("USER", "tester");
        m_daemon = std::make_unique<TestDaemon>();
        m_phone = std::make_unique<TestDevice>(nullptr, u"phone"_s);
    }
    void init()
    {
        m_hash = u"hash%1"_s.arg(++m_number);
    }

    void showsThePicture()
    {
        QSharedPointer<SlowDevice> icon(new SlowDevice);
        const NetworkPacket np = packet(icon, 3);
        Notification notification(np, m_phone.get(), nullptr);
        QVERIFY(!notification.isReady());
        icon->arrive("png");
        QTRY_VERIFY(notification.isReady());
        QCOMPARE(notification.iconPath(), iconFile());
    }

    void doesNotWaitForeverForThePicture()
    {
        QSharedPointer<SlowDevice> icon(new SlowDevice);
        const NetworkPacket np = packet(icon, 3);
        Notification notification(np, m_phone.get(), nullptr);
        QSignalSpy ready(&notification, &Notification::ready);
        QTRY_VERIFY_WITH_TIMEOUT(notification.isReady(), 4000);
        QCOMPARE(notification.title(), u"Hello"_s);
        QVERIFY(!notification.hasIcon());

        // The next one from the same app wants the same picture, which is still on its way
        const NetworkPacket second = packet();
        Notification next(second, m_phone.get(), nullptr);
        QTRY_VERIFY_WITH_TIMEOUT(next.isReady(), 4000);

        icon->arrive("png");
        QTRY_COMPARE(ready.count(), 2);
        QCOMPARE(notification.iconPath(), iconFile());
    }

    /** After a restart of the laptop its pictures are gone, but the phone thinks they are there */
    void aPictureThatIsNotSentIsNotInvented()
    {
        const NetworkPacket np = packet();
        Notification notification(np, m_phone.get(), nullptr);
        QVERIFY(notification.isReady());
        QVERIFY(!notification.hasIcon());
        QTest::qWait(50);
        QVERIFY(!QFile::exists(iconFile()));
    }

    void anEmptyPictureIsFetchedAgain()
    {
        QDir().mkpath(QFileInfo(iconFile()).path());
        QFile empty(iconFile());
        QVERIFY(empty.open(QIODevice::WriteOnly));
        empty.close();
        QSharedPointer<SlowDevice> icon(new SlowDevice);
        const NetworkPacket np = packet(icon, 3);
        Notification notification(np, m_phone.get(), nullptr);
        QVERIFY(!notification.isReady());
        QTest::qWait(20);
        icon->arrive("png");
        QTRY_VERIFY(notification.isReady());
        QCOMPARE(notification.iconPath(), iconFile());
        QCOMPARE(QFileInfo(iconFile()).size(), 3);
    }

    /** The other way round: the picture of a notification of the laptop */
    void theLaptopSendsItsPictures()
    {
        std::unique_ptr<KdeConnectPlugin> plugin(PluginLoader::instance()->instantiatePluginForDevice(u"kdeconnect_sendnotifications"_s, m_phone.get()));
        QVERIFY(plugin);
        Listener listener(plugin.get());
        QImage image(4, 4, QImage::Format_RGB32);
        image.fill(Qt::green);
        const auto icon = listener.iconFromQImage(image);
        QVERIFY(icon);
        QVERIFY(icon->size() > 0);
        QVERIFY(icon->isReadable() || icon->open(QIODevice::ReadOnly));
        QCOMPARE(QImage::fromData(icon->readAll()).size(), image.size());
        QVERIFY(!listener.iconFromQImage(QImage()));
    }
};

QTEST_MAIN(NotificationIconTest)
#include "notificationicontest.moc"
