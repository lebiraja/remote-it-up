/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "../plugins/mirror/mirrorprocess.h"

#include <QDir>
#include <QFile>
#include <QSignalSpy>
#include <QTemporaryDir>
#include <QTest>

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
        write("avahi-browse", ":");
        write("nmap", ":");
        write("scrcpy", "echo \"$@\" > " + at("args").toUtf8() + "\nsleep 60 &\necho $! > " + at("child").toUtf8() + "\nwait");
        // What a loaded webcam driver looks like to the script
        write("grep", "case \"$*\" in *v4l2loopback*) exit 0;; esac\nexec /usr/bin/grep \"$@\"");
        write("v4l2-ctl", "echo 'Card type : mirrored-cam'");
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

    void closingTheWindowIsNoError()
    {
        write("scrcpy", "exit 0");
        QCOMPARE(run(QStringLiteral("screen")), QString());
    }

    void saysWhatIsWrong()
    {
        write("adb", ":");
        QVERIFY(run(QStringLiteral("screen")).startsWith(QLatin1String("No default gateway")));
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
