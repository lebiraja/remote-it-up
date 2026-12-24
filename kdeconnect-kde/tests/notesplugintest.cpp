/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "../plugins/notes/notesstore.h"
#include "core/kdeconnectplugin.h"
#include "core/pluginloader.h"
#include "testdaemon.h"
#include "testdevice.h"

#include <QBuffer>
#include <QTemporaryDir>
#include <QTest>

using namespace Qt::StringLiterals;

class Phone : public TestDevice
{
    Q_OBJECT
public:
    using TestDevice::TestDevice;
    QStringList activeProviderNames() const override
    {
        return m_links;
    }
    QStringList m_links{u"LanLinkProvider"_s};
};

/** The real plugin with a phone that answers by hand */
class NotesPluginTest : public QObject
{
    Q_OBJECT

    QTemporaryDir m_home;
    std::unique_ptr<TestDaemon> m_daemon;
    std::unique_ptr<Phone> m_phone;
    KdeConnectPlugin *m_plugin = nullptr;

    QString asked(const QString &field = u"want"_s) const
    {
        return m_phone->getLastPacket() ? m_phone->getLastPacket()->get<QString>(field) : QString();
    }
    void answer(const QVariantMap &body, const QByteArray &payload = {})
    {
        NetworkPacket np(u"kdeconnect.remoteitup.notes"_s, body);
        if (!payload.isEmpty()) {
            QSharedPointer<QBuffer> buffer(new QBuffer);
            buffer->setData(payload);
            buffer->open(QIODevice::ReadOnly);
            np.setPayload(buffer, payload.size());
        }
        m_plugin->receivePacket(np);
        QTest::qWait(1); // np has to live until the transfer has started
        if (!payload.isEmpty()) {
            QTest::qWait(300);
        }
    }
    void answerList(const QVariantList &notes, const QStringList &withdrawn = {})
    {
        answer({{u"kind"_s, u"list"_s}, {u"ok"_s, true}, {u"notes"_s, notes}, {u"withdrawn"_s, withdrawn}});
    }
    static QVariantMap listed(const QString &key, int audio = 0, const QString &revision = u"r"_s)
    {
        return {{u"key"_s, key}, {u"revision"_s, revision}, {u"audioBytes"_s, audio}, {u"status"_s, u"done"_s}};
    }
    void answerNote(const QString &key, const QString &revision = u"r"_s)
    {
        answer({{u"kind"_s, u"note"_s}, {u"key"_s, key}, {u"revision"_s, revision}, {u"title"_s, QString(u"Note "_s + key)}, {u"createdAt"_s, 1000}, {u"status"_s, u"done"_s}});
    }
    QStringList copied() const
    {
        return NotesStore(NotesStore::defaultFolder(), NotesStore::defaultIndexFile()).keys();
    }
    QByteArray index() const
    {
        QFile file(NotesStore::defaultIndexFile());
        return file.open(QIODevice::ReadOnly) ? file.readAll() : QByteArray();
    }
    void connectAndAsk()
    {
        m_plugin->connected();
        QTRY_COMPARE_WITH_TIMEOUT(asked(), u"list"_s, 5000);
    }

private Q_SLOTS:
    void initTestCase()
    {
        // Never the real notes
        for (const char *name : {"XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME"}) {
            qputenv(name, m_home.filePath(QString::fromLatin1(name)).toUtf8());
        }
        qputenv("HOME", m_home.path().toUtf8());
        QVERIFY(NotesStore::defaultFolder().startsWith(m_home.path()));
        QVERIFY(NotesStore::defaultIndexFile().startsWith(m_home.path()));
        m_daemon = std::make_unique<TestDaemon>();
    }
    void init()
    {
        QDir(NotesStore::defaultFolder()).removeRecursively();
        QFile::remove(NotesStore::defaultIndexFile());
        static int number = 0; // the time of the last list is kept for each phone
        m_phone = std::make_unique<Phone>(nullptr, u"phone%1"_s.arg(++number));
        m_plugin = PluginLoader::instance()->instantiatePluginForDevice(u"kdeconnect_notes"_s, m_phone.get());
        QVERIFY(m_plugin);
    }
    void cleanup()
    {
        delete m_plugin;
        m_phone.reset();
    }

    void copiesOneThingAtATime()
    {
        connectAndAsk();
        answerList({listed(u"1-1"_s, 5), listed(u"2-2"_s)});
        QCOMPARE(asked(), u"note"_s);
        QCOMPARE(asked(u"key"_s), u"1-1"_s);
        answerNote(u"2-2"_s); // not asked for yet
        QVERIFY(copied().isEmpty());
        answerNote(u"1-1"_s);
        QCOMPARE(asked(u"key"_s), u"2-2"_s);
        QVERIFY(index().contains("\"copying\""));
        answerNote(u"2-2"_s);
        QCOMPARE(asked(), u"audio"_s);
        answer({{u"kind"_s, u"audio"_s}, {u"key"_s, u"1-1"_s}}, "sound");
        QCOMPARE(copied(), (QStringList{u"1-1"_s, u"2-2"_s}));
        QVERIFY(index().contains("\"audioBytes\":5"));
        QVERIFY(index().contains("\"idle\""));

        // Looks once more, because the note may have become a diary entry on the way
        QTRY_COMPARE_WITH_TIMEOUT(asked(), u"list"_s, 5000);
        QCOMPARE(m_phone->getLastPacket()->get<QStringList>(u"held"_s), (QStringList{u"1-1"_s, u"2-2"_s}));
        answerList({listed(u"2-2"_s)}, {u"1-1"_s});
        QCOMPARE(copied(), QStringList{u"2-2"_s});
        const int sent = m_phone->getSentPackets();
        QTest::qWait(3500);
        QCOMPARE(m_phone->getSentPackets(), sent);
    }

    void doesNotAskForeverForAnOddFile()
    {
        connectAndAsk();
        answerList({listed(u"1-1"_s, 99)});
        answerNote(u"1-1"_s);
        answer({{u"kind"_s, u"audio"_s}, {u"key"_s, u"1-1"_s}}, "sound"); // not the 99 bytes that were promised
        QTRY_COMPARE_WITH_TIMEOUT(asked(), u"list"_s, 5000);
        answerList({listed(u"1-1"_s, 99)});
        const int sent = m_phone->getSentPackets();
        QTest::qWait(3500);
        QCOMPARE(m_phone->getSentPackets(), sent);
    }

    void leavesRecordingsForWifi()
    {
        m_phone->m_links = {u"BluetoothLinkProvider"_s};
        connectAndAsk();
        answerList({listed(u"1-1"_s, 5)});
        answerNote(u"1-1"_s);
        QCOMPARE(asked(), u"note"_s); // and nothing after it
        QVERIFY(index().contains("\"idle\""));
        // Wi-Fi is back: the recording comes with the next list
        m_phone->m_links = {u"LanLinkProvider"_s};
        answer({{u"kind"_s, u"changed"_s}});
        QTRY_COMPARE_WITH_TIMEOUT(asked(), u"list"_s, 5000);
        answerList({listed(u"1-1"_s, 5)});
        QCOMPARE(asked(), u"audio"_s);
    }

    void goesOnWhenANoteIsGone()
    {
        connectAndAsk();
        answerList({listed(u"1-1"_s), listed(u"2-2"_s)});
        answer({{u"kind"_s, u"gone"_s}, {u"key"_s, u"1-1"_s}});
        QCOMPARE(asked(u"key"_s), u"2-2"_s);
        answerNote(u"2-2"_s);
        QCOMPARE(copied(), QStringList{u"2-2"_s});
    }

    void saysWhyNothingComes()
    {
        connectAndAsk();
        answer({{u"kind"_s, u"list"_s}, {u"ok"_s, false}, {u"why"_s, u"missing"_s}});
        QVERIFY(index().contains("\"missing\""));
    }

    void keepsEverythingWhenTheListFails()
    {
        connectAndAsk();
        answerList({listed(u"1-1"_s)});
        answerNote(u"1-1"_s);
        answer({{u"kind"_s, u"changed"_s}});
        QTRY_COMPARE_WITH_TIMEOUT(asked(), u"list"_s, 5000);
        answer({{u"kind"_s, u"list"_s}, {u"ok"_s, false}, {u"why"_s, u"failed"_s}});
        QCOMPARE(copied(), QStringList{u"1-1"_s});
        QVERIFY(!index().contains("\"onPhone\":false"));
    }
};

QTEST_GUILESS_MAIN(NotesPluginTest)

#include "notesplugintest.moc"
