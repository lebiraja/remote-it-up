/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "../plugins/mirror/mirrorprocess.h"

#include <QDir>
#include <QFile>
#include <QSignalSpy>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTemporaryDir>
#include <QTest>

#include <csignal>
#include <sched.h>
#include <sys/resource.h>

/** Runs the real `mirrored` script with stand-ins for adb, scrcpy and the network tools. */
class MirrorProcessTest : public QObject
{
    Q_OBJECT

private Q_SLOTS:
    void init()
    {
        m_dir.reset(new QTemporaryDir);
        qputenv("PATH", QByteArray(m_dir->path().toUtf8() + ":/usr/bin"));
        qputenv("XDG_STATE_HOME", m_dir->path().toUtf8());
        write("adb", "case \"$*\" in devices) printf 'List\\nabc\\tdevice\\n';; esac");
        write("ip", ":");
        write("pactl", ":");
        write("avahi-browse", ":");
        write("nmap", ":");
        write("scrcpy", "echo \"$@\" > " + at("args").toUtf8() + "\nsleep 60 &\necho $! > " + at("child").toUtf8() + "\nwait");
        // What a loaded webcam driver looks like to the script
        write("grep", "case \"$*\" in *v4l2loopback*) exit 0;; esac\nexec /usr/bin/grep \"$@\"");
        write("v4l2-ctl", "case \"$*\" in *keep_format*) echo \"$@\" >> " + at("driver").toUtf8() + ";; esac\necho 'Card type : mirrored-cam'");
    }

    void startsWhatWasAsked_data()
    {
        QTest::addColumn<QString>("mode");
        QTest::addColumn<QStringList>("wanted");
        QTest::addColumn<bool>("webcam");
        QTest::newRow("screen") << "screen" << QStringList{QStringLiteral("-s abc")} << false;
        QTest::newRow("back") << "back" << QStringList{QStringLiteral("-s abc"), QStringLiteral("--camera-facing=back"), QStringLiteral("--no-audio"), QStringLiteral("--v4l2-sink=/dev/video")} << true;
        QTest::newRow("front") << "front" << QStringList{QStringLiteral("-s abc"), QStringLiteral("--camera-facing=front"), QStringLiteral("--no-audio"), QStringLiteral("--v4l2-sink=/dev/video")} << true;
    }

    void startsWhatWasAsked()
    {
        QFETCH(QString, mode);
        QFETCH(QStringList, wanted);
        QFETCH(bool, webcam);
        if (webcam && QDir(QStringLiteral("/dev")).entryList({QStringLiteral("video*")}, QDir::System).isEmpty()) {
            QSKIP("needs a video device node");
        }
        MirrorProcess process(QStringLiteral(MIRRORED), mode, QString());
        process.start();
        QTRY_VERIFY_WITH_TIMEOUT(QFile::exists(at("child")), 10000);
        const QString args = read("args");
        for (const QString &arg : wanted) {
            QVERIFY2(args.contains(arg), qPrintable(args));
        }
        QCOMPARE(args.contains(QLatin1String("--video-source=camera")), webcam);
    }

    /** An app in a call keeps the webcam only if one script goes on and the driver holds the picture meanwhile */
    void turnsWhileAnAppIsWatching()
    {
        if (QDir(QStringLiteral("/dev")).entryList({QStringLiteral("video*")}, QDir::System).isEmpty()) {
            QSKIP("needs a video device node");
        }
        // Like adb, which reads the input that the changes come in on
        write("adb", "case \"$*\" in devices) printf 'List\\nabc\\tdevice\\n';; *) cat;; esac");
        write("scrcpy", "echo \"$@\" >> " + at("args").toUtf8() + "\ncat " + at("driver").toUtf8() + " >> " + at("args").toUtf8() + "\necho $$ > " + at("child").toUtf8() + "\nsleep 60");
        MirrorProcess process(QStringLiteral(MIRRORED), QStringLiteral("back"), QString(), QStringLiteral("180"));
        QSignalSpy ended(&process, &MirrorProcess::ended);
        process.start();
        QTRY_VERIFY_WITH_TIMEOUT(read("args").contains(QLatin1String("--capture-orientation=180")), 10000);
        QVERIFY(!read("args").contains(QLatin1String("keep_format=1")));

        process.showCamera(QStringLiteral("back"), QStringLiteral("flip270"));
        QTRY_VERIFY_WITH_TIMEOUT(read("args").contains(QLatin1String("--capture-orientation=flip270")), 5000);
        const QString turned = read("args").section(QLatin1String("--capture-orientation=180"), 1);
        QVERIFY2(turned.contains(QLatin1String("--crop=1080:1920:")), qPrintable(turned)); // 1920x1080 once it is turned
        QVERIFY2(turned.contains(QLatin1String("keep_format=1")), qPrintable(turned));

        process.showCamera(QStringLiteral("front"), QStringLiteral("0"));
        QTRY_VERIFY_WITH_TIMEOUT(read("args").contains(QLatin1String("--camera-facing=front")), 5000);
        QVERIFY(!read("args").section(QLatin1String("--camera-facing=front"), 1).contains(QLatin1String("--crop")));
        QCOMPARE(process.state(), QProcess::Running);
        QCOMPARE(ended.count(), 0);

        process.stop();
        QVERIFY2(read("driver").trimmed().endsWith(QLatin1String("keep_format=0")), qPrintable(read("driver"))); // or apps list a webcam that is off
    }

    void stoppingEndsScrcpyToo()
    {
        MirrorProcess process(QStringLiteral(MIRRORED), QStringLiteral("screen"), QString());
        QSignalSpy ended(&process, &MirrorProcess::ended);
        process.start();
        QTRY_VERIFY_WITH_TIMEOUT(!read("child").isEmpty(), 10000);
        const QString child = QStringLiteral("/proc/") + read("child").trimmed();
        QVERIFY(QFile::exists(child));
        process.stop();
        QCOMPARE(process.state(), QProcess::NotRunning);
        QTRY_VERIFY(!QFile::exists(child));
        QCOMPARE(ended.count(), 0); // it was asked to stop, that is not an error
    }

    /** scrcpy can hang when the sound changes. One that stayed behind blocked the sound of every new app. */
    void stoppingEndsAScrcpyThatHangs()
    {
        write("scrcpy", "trap '' TERM\necho $$ > " + at("child").toUtf8() + "\nwhile :; do sleep 0.2; done");
        MirrorProcess process(QStringLiteral(MIRRORED), QStringLiteral("screen"), QString());
        process.start();
        QTRY_VERIFY_WITH_TIMEOUT(!read("child").isEmpty(), 10000);
        const QString child = QStringLiteral("/proc/") + read("child").trimmed();
        QVERIFY(QFile::exists(child));
        process.stop();
        QTRY_VERIFY_WITH_TIMEOUT(!QFile::exists(child), 1000);
    }

    void aScriptThatDiesTakesScrcpyAlong()
    {
        write("scrcpy", "trap '' TERM\necho $$ > " + at("child").toUtf8() + "\nwhile :; do sleep 0.2; done");
        MirrorProcess process(QStringLiteral(MIRRORED), QStringLiteral("screen"), QString());
        QSignalSpy ended(&process, &MirrorProcess::ended);
        process.start();
        QTRY_VERIFY_WITH_TIMEOUT(!read("child").isEmpty(), 10000);
        const QString child = QStringLiteral("/proc/") + read("child").trimmed();
        ::kill(static_cast<pid_t>(process.processId()), SIGKILL);
        QTRY_COMPARE(ended.count(), 1);
        QTRY_VERIFY_WITH_TIMEOUT(!QFile::exists(child), 1000);
    }

    /** The window was closed or the phone went away, but scrcpy never ends */
    void aDeadMirrorIsNoticed()
    {
        QTcpServer server;
        QVERIFY(server.listen(QHostAddress::LocalHost));
        qputenv("MIRRORED_WATCH_SECONDS", "0.3");
        write("scrcpy",
              "trap '' TERM\nexec 7<>/dev/tcp/127.0.0.1/" + QByteArray::number(server.serverPort()) + "\necho $$ > " + at("child").toUtf8()
                  + "\nsleep 1.5\necho > " + at("closing").toUtf8() + "\nexec 7>&-\nwhile :; do sleep 0.2; done");
        MirrorProcess process(QStringLiteral(MIRRORED), QStringLiteral("screen"), QString());
        QSignalSpy ended(&process, &MirrorProcess::ended);
        process.start();
        QTRY_VERIFY_WITH_TIMEOUT(QFile::exists(at("closing")), 10000);
        QCOMPARE(ended.count(), 0); // left alone while it is connected
        QTRY_COMPARE_WITH_TIMEOUT(ended.count(), 1, 5000);
        QVERIFY(!QFile::exists(QStringLiteral("/proc/") + read("child").trimmed()));
        QCOMPARE(ended[0][0].toString(), QString()); // the phone is still there: nothing to complain about
        qunsetenv("MIRRORED_WATCH_SECONDS");
    }

    /** The service itself runs at the lowest priority, which made picture and sound stutter */
    void runsAtNormalPriority()
    {
        write("scrcpy", "{ chrt -p $$; ionice -p $$; echo nice $(ps -o ni= -p $$); } > " + at("args").toUtf8() + "\nexit 0");
        const sched_param none{};
        QCOMPARE(sched_setscheduler(0, SCHED_IDLE, &none), 0);
        const QString error = run(QStringLiteral("screen"));
        sched_setscheduler(0, SCHED_OTHER, &none);
        QCOMPARE(error, QString());
        QVERIFY2(read("args").contains(QLatin1String("SCHED_OTHER")), qPrintable(read("args")));
        QVERIFY2(read("args").contains(QLatin1String("nice 0")), qPrintable(read("args")));
        QVERIFY2(!read("args").contains(QLatin1String("\nidle")), qPrintable(read("args")));
    }

    void soundIsLeftOutWhenItIsStuck_data()
    {
        QTest::addColumn<QByteArray>("pactl");
        QTest::addColumn<bool>("sound");
        QTest::newRow("answers") << QByteArray("exit 0") << true;
        QTest::newRow("stuck") << QByteArray("exec sleep 30") << false;
    }
    void soundIsLeftOutWhenItIsStuck()
    {
        QFETCH(QByteArray, pactl);
        QFETCH(bool, sound);
        write("pactl", pactl);
        MirrorProcess process(QStringLiteral(MIRRORED), QStringLiteral("screen"), QString());
        process.start();
        QTRY_VERIFY_WITH_TIMEOUT(!read("child").isEmpty(), 10000);
        QCOMPARE(!read("args").contains(QLatin1String("--no-audio")), sound);
    }

    void saysWhatScrcpySaid()
    {
        write("scrcpy", "echo 'INFO: hello'\necho 'ERROR: Could not open camera'\nexit 1");
        const QString error = run(QStringLiteral("screen"));
        QVERIFY2(error.contains(QLatin1String("Could not open camera")), qPrintable(error));
        QVERIFY(!error.contains(QLatin1String("INFO")));
    }

    void closingTheWindowIsNoError()
    {
        write("scrcpy", "exit 0");
        QCOMPARE(run(QStringLiteral("screen")), QString());
    }

    void saysWhatIsWrong()
    {
        write("adb", ":");
        QVERIFY(run(QStringLiteral("screen")).startsWith(QLatin1String("This laptop is not on a network")));
    }

    void onlyTriesTheKnownAddress()
    {
        write("adb", "echo \"$@\" >> " + at("calls").toUtf8());
        write("ip", "echo default via 192.0.2.1 dev x");
        write("nmap", "echo \"$@\" >> " + at("calls").toUtf8());
        MirrorProcess process(QStringLiteral(MIRRORED), QStringLiteral("screen"), QStringLiteral("127.0.0.9"));
        QSignalSpy ended(&process, &MirrorProcess::ended);
        process.start();
        QVERIFY(ended.wait(15000));
        QVERIFY(read("calls").contains(QLatin1String("127.0.0.9")));
        QVERIFY2(!read("calls").contains(QLatin1String("192.0.2.1")), qPrintable(read("calls")));
        QVERIFY(ended[0][0].toString().startsWith(QLatin1String("Cannot find the phone")));
    }

    void neverAsksForAPassword()
    {
        write("grep", "exit 1"); // the driver is not loaded
        write("sudo", "touch " + at("asked").toUtf8());
        QVERIFY(run(QStringLiteral("back")).startsWith(QLatin1String("The webcam driver is not loaded.")));
        QVERIFY(!QFile::exists(at("asked")));
    }

    void missingScript()
    {
        MirrorProcess process(at("nothing"), QStringLiteral("screen"), QString());
        QSignalSpy ended(&process, &MirrorProcess::ended);
        process.start();
        QTRY_COMPARE(ended.count(), 1);
        QVERIFY(!ended[0][0].toString().isEmpty());
    }

    void reasonIsTheLastMessage()
    {
        QCOMPARE(MirrorProcess::reason(QStringLiteral("mirrored: looking\n  INFO: x\nmirrored: Lost it\n\n  Replug\nother\n")), QStringLiteral("Lost it\nReplug"));
        QCOMPARE(MirrorProcess::reason(QString()), QString());
    }

private:
    QString at(const char *name) const
    {
        return m_dir->filePath(QString::fromLatin1(name));
    }
    QString read(const char *name) const
    {
        QFile file(at(name));
        return file.open(QFile::ReadOnly) ? QString::fromUtf8(file.readAll()) : QString();
    }
    void write(const char *name, const QByteArray &body)
    {
        QFile file(at(name));
        QVERIFY(file.open(QFile::WriteOnly));
        file.write("#!/bin/sh\n" + body + "\n");
        file.close();
        file.setPermissions(QFile::ReadOwner | QFile::WriteOwner | QFile::ExeOwner);
    }
    QString run(const QString &mode)
    {
        MirrorProcess process(QStringLiteral(MIRRORED), mode, QString());
        QSignalSpy ended(&process, &MirrorProcess::ended);
        process.start();
        return ended.wait(15000) ? ended[0][0].toString() : QStringLiteral("still running");
    }

    std::unique_ptr<QTemporaryDir> m_dir;
};

QTEST_GUILESS_MAIN(MirrorProcessTest)
#include "mirrorprocesstest.moc"
