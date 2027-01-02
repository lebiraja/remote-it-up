/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR
 * LicenseRef-KDE-Accepted-GPL
 */

#include "../plugins/laptopfiles/safefolder.h"
#include "core/kdeconnectplugin.h"
#include "core/pluginloader.h"
#include "testdaemon.h"
#include "testdevice.h"

#include <QCryptographicHash>
#include <QStandardPaths>
#include <QTemporaryDir>
#include <QTest>

#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

using namespace Qt::StringLiterals;

class LaptopFilesPluginTest : public QObject
{
    Q_OBJECT

    QTemporaryDir m_home;
    std::unique_ptr<TestDaemon> m_daemon;
    std::unique_ptr<TestDevice> m_phone;
    std::unique_ptr<KdeConnectPlugin> m_plugin;
    QString m_root;

    static bool writeFile(const QString &path, const QByteArray &contents = {})
    {
        QFile file(path);
        return file.open(QIODevice::WriteOnly) && file.write(contents) == contents.size() && file.flush();
    }

    void request(const QString &action, QVariantMap fields = {})
    {
        fields.insert(u"action"_s, action);
        m_plugin->receivePacket(NetworkPacket(u"kdeconnect.remoteitup.files.request"_s, fields));
    }

    void list(const QString &path = {}, const QString &root = u"downloads"_s)
    {
        request(u"list"_s, {{u"root"_s, root}, {u"path"_s, path}});
    }

    void get(const QString &id, qint64 offset = 0, qint64 size = -1, qint64 modified = -1, const QString &path = u"file"_s)
    {
        request(u"get"_s,
                {{u"root"_s, u"downloads"_s}, {u"path"_s, path}, {u"transfer"_s, id}, {u"offset"_s, offset}, {u"size"_s, size}, {u"modified"_s, modified}});
    }

    QString last(const QString &field = u"state"_s) const
    {
        const auto *packet = m_phone->getLastPacket();
        return packet ? packet->get<QString>(field) : QString();
    }

private Q_SLOTS:
    void initTestCase()
    {
        QVERIFY(m_home.isValid());
        const QString config = m_home.filePath(u"config"_s);
        QVERIFY(QDir().mkpath(config));
        qputenv("HOME", QFile::encodeName(m_home.path()));
        qputenv("XDG_CONFIG_HOME", QFile::encodeName(config));
        qputenv("XDG_DATA_HOME", QFile::encodeName(m_home.filePath(u"data"_s)));
        qputenv("XDG_CACHE_HOME", QFile::encodeName(m_home.filePath(u"cache"_s)));
        const QByteArray busAddress = "unix:path=" + QFile::encodeName(m_home.filePath(u"no-bus"_s));
        qputenv("DBUS_SESSION_BUS_ADDRESS", busAddress);
        QVERIFY(writeFile(QDir(config).filePath(u"user-dirs.dirs"_s),
                          "XDG_DOWNLOAD_DIR=\"$HOME/Downloads\"\n"
                          "XDG_DOCUMENTS_DIR=\"$HOME/Documents\"\n"
                          "XDG_DESKTOP_DIR=\"$HOME\"\n"
                          "XDG_PICTURES_DIR=\"$HOME/Missing\"\n"));
        m_root = m_home.filePath(u"Downloads"_s);
        QCOMPARE(QStandardPaths::writableLocation(QStandardPaths::DownloadLocation), m_root);
        m_daemon = std::make_unique<TestDaemon>();
    }

    void init()
    {
        QVERIFY(QDir().mkpath(m_root));
        m_phone = std::make_unique<TestDevice>(nullptr, QUuid::createUuid().toString(QUuid::Id128));
        m_plugin.reset(PluginLoader::instance()->instantiatePluginForDevice(u"kdeconnect_laptopfiles"_s, m_phone.get()));
        QVERIFY(m_plugin);
    }

    void cleanup()
    {
        m_plugin.reset();
        m_phone.reset();
        QVERIFY(QDir(m_root).removeRecursively());
    }

    void safeFolder()
    {
        QTemporaryDir outside;
        QVERIFY(outside.isValid());
        QVERIFY(writeFile(outside.filePath(u"outside"_s), "outside"));
        QVERIFY(QDir(m_root).mkdir(u"nested"_s));
        QVERIFY(writeFile(m_root + u"/nested/file"_s, "inside"));
        QVERIFY(writeFile(m_root + u"/.hidden"_s));
        QVERIFY(QFile::link(outside.filePath(u"outside"_s), m_root + u"/file-link"_s));
        QVERIFY(QFile::link(outside.path(), m_root + u"/folder-link"_s));
        QVERIFY(QFile::link(m_root + u"/.hidden"_s, m_root + u"/hidden-link"_s));
        QCOMPARE(mkfifo(QFile::encodeName(m_root + u"/fifo"_s).constData(), 0600), 0);

        const SafeFolder folder(m_root);
        QVERIFY(!folder.openFile(u"../outside"_s));
        QVERIFY(!folder.openFile(outside.filePath(u"outside"_s)));
        QVERIFY(!folder.openFile(u".hidden"_s));
        QVERIFY(!folder.openFile(u"file-link"_s));
        QVERIFY(!folder.openFile(u"folder-link/outside"_s));
        QCOMPARE(folder.openFolder(u"folder-link"_s), -1);
        QVERIFY(!folder.openFile(u"hidden-link"_s));
        QVERIFY(!folder.openFile(u"fifo"_s));
        const auto file = folder.openFile(u"nested/file"_s);
        QVERIFY(file);
        QCOMPARE(file->readAll(), QByteArray("inside"));
    }

    void rootsAndUnknownRoot()
    {
        QVERIFY(QDir().mkpath(m_home.filePath(u"Documents"_s)));
        request(u"roots"_s);
        QCOMPARE(last(), u"roots"_s);
        const auto roots = m_phone->getLastPacket()->get<QVariantList>(u"roots"_s);
        QCOMPARE(roots.size(), 2);
        QCOMPARE(roots[0].toMap().value(u"id"_s).toString(), u"downloads"_s);
        QCOMPARE(roots[1].toMap().value(u"id"_s).toString(), u"documents"_s);
        for (const auto &root : roots) {
            QCOMPARE(root.toMap().size(), 2);
            QVERIFY(!root.toMap().value(u"name"_s).toString().isEmpty());
        }

        m_plugin->config()->setList(u"folders"_s, {u"documents"_s});
        request(u"roots"_s);
        QCOMPARE(m_phone->getLastPacket()->get<QVariantList>(u"roots"_s), QVariantList{roots[1]});
        list();
        QCOMPARE(last(u"reason"_s), u"not-allowed"_s);
        list({}, u"unknown"_s);
        QCOMPARE(last(), u"error"_s);
        QCOMPARE(last(u"reason"_s), u"not-allowed"_s);
        QCOMPARE(last(u"root"_s), u"unknown"_s);

        m_plugin->config()->setList(u"folders"_s, {});
        request(u"roots"_s);
        QVERIFY(m_phone->getLastPacket()->get<QVariantList>(u"roots"_s).isEmpty());
    }

    void listOrderAndLimit()
    {
        QVERIFY(QDir(m_root).mkdir(u"listing"_s));
        const QDir dir(m_root + u"/listing"_s);
        QVERIFY(dir.mkdir(u"Zulu"_s));
        QVERIFY(dir.mkdir(u"bat"_s));
        QVERIFY(writeFile(dir.filePath(u"Alpha"_s), "abc"));
        QVERIFY(writeFile(dir.filePath(u"Zebra"_s)));
        QVERIFY(writeFile(dir.filePath(u".hidden"_s)));
        QVERIFY(QFile::link(dir.filePath(u"Alpha"_s), dir.filePath(u"linked"_s)));
        QCOMPARE(mkfifo(QFile::encodeName(dir.filePath(u"pipe"_s)).constData(), 0600), 0);
        const QByteArray invalid = QFile::encodeName(dir.absolutePath()) + "/invalid-\xff";
        const int fd = open(invalid.constData(), O_CREAT | O_WRONLY | O_CLOEXEC, 0600);
        QVERIFY(fd >= 0);
        close(fd);

        list(u"listing"_s);
        QCOMPARE(last(), u"list"_s);
        QCOMPARE(last(u"root"_s), u"downloads"_s);
        QCOMPARE(last(u"path"_s), u"listing"_s);
        auto entries = m_phone->getLastPacket()->get<QVariantList>(u"entries"_s);
        QVERIFY(!m_phone->getLastPacket()->get<bool>(u"more"_s));
        QCOMPARE(entries.size(), 4);
        QCOMPARE(entries[0].toMap().value(u"name"_s).toString(), u"bat"_s);
        QCOMPARE(entries[1].toMap().value(u"name"_s).toString(), u"Zulu"_s);
        QCOMPARE(entries[2].toMap().value(u"name"_s).toString(), u"Alpha"_s);
        QCOMPARE(entries[2].toMap().value(u"size"_s).toLongLong(), 3);
        QVERIFY(entries[2].toMap().value(u"modified"_s).toLongLong() > 0);
        QCOMPARE(entries[3].toMap().value(u"name"_s).toString(), u"Zebra"_s);
        QCOMPARE(unlink(invalid.constData()), 0);

        for (int i = 2000; i >= 0; --i) {
            QVERIFY(writeFile(dir.filePath(u"row%1"_s.arg(i, 4, 10, u'0'))));
        }
        list(u"listing"_s);
        entries = m_phone->getLastPacket()->get<QVariantList>(u"entries"_s);
        QVERIFY(m_phone->getLastPacket()->get<bool>(u"more"_s));
        QCOMPARE(entries.size(), 2000);
        QVERIFY(entries[0].toMap().value(u"folder"_s).toBool());
        QVERIFY(entries[1].toMap().value(u"folder"_s).toBool());
        QCOMPARE(entries.last().toMap().value(u"name"_s).toString(), u"row1996"_s);
    }

    void resumeAndAlreadyAtEnd()
    {
        QByteArray contents(1024 * 1024 + 1, 'a');
        contents.append("end");
        QVERIFY(writeFile(m_root + u"/file"_s, contents));
        list();
        const auto entry = m_phone->getLastPacket()->get<QVariantList>(u"entries"_s).first().toMap();
        const auto size = entry.value(u"size"_s).toLongLong();
        const auto modified = entry.value(u"modified"_s).toLongLong();

        get(u"resume"_s, size - 3, size, modified);
        QCOMPARE(last(), u"file"_s);
        QCOMPARE(last(u"transfer"_s), u"resume"_s);
        const auto *packet = m_phone->getLastPacket();
        QCOMPARE(packet->get<qint64>(u"offset"_s), size - 3);
        QCOMPARE(packet->get<qint64>(u"size"_s), size);
        QCOMPARE(packet->get<qint64>(u"modified"_s), modified);
        QCOMPARE(packet->payloadSize(), 3);
        const auto payload = packet->payload();
        QVERIFY(payload);
        QCOMPARE(payload->pos(), size - 3);
        QCOMPARE(payload->readAll(), QByteArray("end"));
        QCOMPARE(last(), u"file"_s);
        payload->close();
        QTRY_COMPARE(last(), u"done"_s);
        QCOMPARE(last(u"transfer"_s), u"resume"_s);
        const QString hash = QString::fromLatin1(QCryptographicHash::hash(contents, QCryptographicHash::Sha256).toHex());
        QCOMPARE(last(u"sha256"_s), hash);

        get(u"end"_s, size, size, modified);
        QCOMPARE(last(), u"file"_s);
        QVERIFY(!m_phone->getLastPacket()->hasPayload());
        QVERIFY(!m_phone->getLastPacket()->payload());
        QTRY_COMPARE(last(), u"done"_s);
        QCOMPARE(last(u"sha256"_s), hash);
    }

    void changedAndMissing()
    {
        QVERIFY(writeFile(m_root + u"/file"_s, "abc"));
        list();
        const auto entry = m_phone->getLastPacket()->get<QVariantList>(u"entries"_s).first().toMap();
        const auto modified = entry.value(u"modified"_s).toLongLong();
        get(u"bad-size"_s, 1, 4, modified);
        QCOMPARE(last(u"reason"_s), u"changed"_s);
        get(u"bad-date"_s, 1, 3, modified - 1);
        QCOMPARE(last(u"reason"_s), u"changed"_s);
        get(u"negative"_s, -1);
        QCOMPARE(last(u"reason"_s), u"changed"_s);
        get(u"past-end"_s, 4, 3, modified);
        QCOMPARE(last(u"reason"_s), u"changed"_s);
        get(u"missing"_s, 0, -1, -1, u"missing"_s);
        QCOMPARE(last(u"reason"_s), u"not-found"_s);

        get(u"grows"_s);
        QCOMPARE(last(), u"file"_s);
        const auto payload = m_phone->getLastPacket()->payload();
        QVERIFY(payload);
        QVERIFY(writeFile(m_root + u"/file"_s, "abcd"));
        QCOMPARE(payload->readAll(), QByteArray("abc"));
        payload->close();
        QTRY_COMPARE(last(), u"error"_s);
        QCOMPARE(last(u"reason"_s), u"changed"_s);
    }

    void busyAndCancel()
    {
        QVERIFY(writeFile(m_root + u"/file"_s, "abc"));
        get(u"one"_s);
        QCOMPARE(last(), u"file"_s);
        const auto one = m_phone->getLastPacket()->payload();
        get(u"two"_s);
        QCOMPARE(last(), u"file"_s);
        const auto two = m_phone->getLastPacket()->payload();
        get(u"three"_s);
        QCOMPARE(last(), u"error"_s);
        QCOMPARE(last(u"reason"_s), u"busy"_s);

        request(u"cancel"_s, {{u"transfer"_s, u"one"_s}});
        QVERIFY(!one->isOpen());
        QVERIFY(two->isOpen());
        get(u"one"_s);
        QCOMPARE(last(), u"file"_s);
        const auto replacement = m_phone->getLastPacket()->payload();
        const int sent = m_phone->getSentPackets();
        m_plugin.reset();
        QVERIFY(!two->isOpen());
        QVERIFY(!replacement->isOpen());
        QCoreApplication::processEvents();
        QCOMPARE(m_phone->getSentPackets(), sent);
    }

    void prematureClose()
    {
        QVERIFY(writeFile(m_root + u"/file"_s, "abc"));
        get(u"close"_s);
        QCOMPARE(last(), u"file"_s);
        const auto payload = m_phone->getLastPacket()->payload();
        QVERIFY(payload);
        QCOMPARE(payload->read(1), QByteArray("a"));
        payload->close();
        QTRY_COMPARE(last(), u"error"_s);
        QCOMPARE(last(u"reason"_s), u"unreadable"_s);
    }
};

QTEST_GUILESS_MAIN(LaptopFilesPluginTest)

#include "laptopfilesplugintest.moc"
