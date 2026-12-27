/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "../app/camera/cameracontrol.h"
#include "../app/camera/camerafeed.h"

#include <QDBusConnection>
#include <QDir>
#include <QFile>
#include <QSignalSpy>
#include <QTemporaryDir>
#include <QTest>

using namespace Qt::StringLiterals;

/** Stands in for plugins/mirror */
class FakeMirror : public QObject
{
    Q_OBJECT
    Q_CLASSINFO("D-Bus Interface", "org.kde.kdeconnect.device.mirror")
    Q_PROPERTY(QStringList active MEMBER m_active)

public:
    QStringList m_active;
    bool m_broken = false;
    int m_turns = 0;
    int m_flips = 0;

public Q_SLOTS:
    Q_SCRIPTABLE void toggle(const QString &mode)
    {
        const bool was = m_active.contains(mode);
        m_active.removeIf([](const QString &m) {
            return m != "screen"_L1;
        });
        if (!was && !m_broken) {
            m_active << mode;
        }
        Q_EMIT activeChanged();
    }

    Q_SCRIPTABLE void turnCamera()
    {
        ++m_turns;
    }
    Q_SCRIPTABLE void flipCamera()
    {
        ++m_flips;
    }

Q_SIGNALS:
    Q_SCRIPTABLE void activeChanged();
};

class CameraFeedTest : public QObject
{
    Q_OBJECT

private Q_SLOTS:
    void findsTheVirtualWebcam()
    {
        QTemporaryDir dir;
        const auto add = [&dir](const QString &node, const QByteArray &name) {
            QDir(dir.path()).mkpath(node);
            QFile file(dir.filePath(node + u"/name"_s));
            QVERIFY(file.open(QIODevice::WriteOnly));
            file.write(name);
        };
        add(u"video0"_s, "USB2.0 HD UVC WebCam\n");
        QCOMPARE(CameraFeed::findDevice(dir.path()), QString());
        add(u"video7"_s, "mirrored-cam\n");
        QCOMPARE(CameraFeed::findDevice(dir.path()), u"/dev/video7"_s);
    }

    void waitsWithoutADevice()
    {
        qputenv("REMOTEITUP_CAMERA", "/dev/null");
        QVideoSink sink;
        CameraFeed feed;
        feed.setRunning(true);
        QVERIFY(!feed.running()); // nothing to show it on
        feed.setProperty("sink", QVariant::fromValue(&sink));
        feed.setRunning(true);
        QVERIFY(feed.running());
        QTest::qWait(400);
        QVERIFY(!feed.live());
        feed.setRunning(false);
        QVERIFY(!feed.running());
    }

    void controlsTheService()
    {
        auto bus = QDBusConnection::sessionBus();
        if (!bus.registerService(u"org.kde.kdeconnect"_s)) {
            QSKIP("needs a session bus without a running service");
        }
        FakeMirror mirror;
        mirror.m_active = {u"screen"_s};
        QVERIFY(bus.registerObject(u"/modules/kdeconnect/devices/abc/mirror"_s, &mirror, QDBusConnection::ExportScriptableContents | QDBusConnection::ExportAllProperties));

        CameraControl control;
        control.setDevice(u"abc"_s);
        QCOMPARE(control.active(), QString()); // the screen is not a camera
        control.stop(); // must not turn anything on
        QCOMPARE(mirror.m_active, QStringList{u"screen"_s});

        control.show(u"back"_s);
        QCOMPARE(control.active(), u"back"_s);
        control.show(u"back"_s); // asking twice must not turn it off
        QCOMPARE(control.active(), u"back"_s);
        control.show(u"front"_s);
        QCOMPARE(control.active(), u"front"_s);

        control.turn();
        QCOMPARE(mirror.m_turns, 1);
        control.flip();
        QCOMPARE(mirror.m_flips, 1);

        QSignalSpy changed(&control, &CameraControl::activeChanged);
        mirror.toggle(u"front"_s); // turned off somewhere else
        QTRY_COMPARE(control.active(), QString());
        QCOMPARE(changed.count(), 1);

        control.show(u"back"_s);
        control.stop();
        QCOMPARE(mirror.m_active, QStringList{u"screen"_s});

        mirror.m_broken = true;
        control.show(u"back"_s);
        QCOMPARE(control.active(), QString());
    }
};

QTEST_GUILESS_MAIN(CameraFeedTest)

#include "camerafeedtest.moc"
