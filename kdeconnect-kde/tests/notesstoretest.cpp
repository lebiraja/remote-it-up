/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "../plugins/notes/notesstore.h"

#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QTemporaryDir>
#include <QTest>
#include <QTimeZone>

using namespace Qt::StringLiterals;

class NotesStoreTest : public QObject
{
    Q_OBJECT

    std::unique_ptr<QTemporaryDir> m_dir;

    NotesStore store() const
    {
        return NotesStore(m_dir->filePath(u"notes"_s), m_dir->filePath(u"data/notes.json"_s));
    }
    static QJsonObject note(const QString &key, const QString &title, const QString &revision = u"r1"_s)
    {
        return {{u"key"_s, key},
                {u"title"_s, title},
                {u"revision"_s, revision},
                {u"createdAt"_s, qint64(1766570400000)},
                {u"durationMs"_s, 65000},
                {u"status"_s, u"done"_s},
                {u"summary"_s, u"## Summary\n- **Ship** the panel\n\n## Action items\n- [ ] Buy tea"_s},
                {u"segments"_s, QJsonArray{QJsonObject{{u"start"_s, 61000}, {u"end"_s, 64000}, {u"speaker"_s, u"Priya"_s}, {u"text"_s, u"Hello there"_s}}}}};
    }
    static QJsonArray phone(const QString &key, const QString &revision = u"r1"_s, qint64 audio = 0, const QString &status = u"done"_s)
    {
        return {QJsonObject{{u"key"_s, key}, {u"revision"_s, revision}, {u"audioBytes"_s, audio}, {u"status"_s, status}}};
    }
    QStringList folders() const
    {
        return QDir(m_dir->filePath(u"notes"_s)).entryList(QDir::Dirs | QDir::NoDotAndDotDot);
    }
    static void write(const QString &path, const QByteArray &data)
    {
        QFile file(path);
        QVERIFY(file.open(QIODevice::WriteOnly));
        file.write(data);
    }

private Q_SLOTS:
    void initTestCase()
    {
        qputenv("TZ", "UTC");
    }
    void init()
    {
        m_dir = std::make_unique<QTemporaryDir>();
    }

    void keys_data()
    {
        QTest::addColumn<QString>("key");
        QTest::addColumn<bool>("valid");
        QTest::newRow("good") << u"12-1766570400000"_s << true;
        QTest::newRow("empty") << QString() << false;
        QTest::newRow("path") << u"../1-2"_s << false;
        QTest::newRow("line break") << u"1-2\n"_s << false;
        QTest::newRow("no time") << u"12"_s << false;
    }
    void keys()
    {
        QFETCH(QString, key);
        QFETCH(bool, valid);
        QCOMPARE(NotesStore::isKey(key), valid);
        QCOMPARE(store().save(note(key, u"x"_s)), valid);
    }

    void copiesOnlyWhatChanged()
    {
        NotesStore notes = store();
        QCOMPARE(notes.compare(phone(u"1-5"_s)).notes, QStringList{u"1-5"_s});
        QVERIFY(notes.save(note(u"1-5"_s, u"Plan"_s)));
        QVERIFY(notes.compare(phone(u"1-5"_s)).notes.isEmpty());
        QVERIFY(store().compare(phone(u"1-5"_s)).notes.isEmpty()); // also after a restart
        QCOMPARE(notes.compare(phone(u"1-5"_s, u"r2"_s)).notes, QStringList{u"1-5"_s});
    }

    void waitsUntilTheNoteIsFinished()
    {
        NotesStore notes = store();
        for (const QString &status : {u"working"_s, u"no_text"_s, u"no_summary"_s, u"failed"_s, QString()}) {
            const auto wanted = notes.compare(phone(u"1-5"_s, u"r1"_s, 9, status));
            QVERIFY(wanted.notes.isEmpty() && wanted.audio.isEmpty());
        }
        QCOMPARE(notes.compare(phone(u"1-5"_s, u"r1"_s, 9)).audio, QStringList{u"1-5"_s});
        // Summarized again: the copy stays, and is not taken for deleted
        QVERIFY(notes.save(note(u"1-5"_s, u"Plan"_s)));
        QVERIFY(notes.compare(phone(u"1-5"_s, u"r2"_s, 0, u"working"_s)).notes.isEmpty());
        QVERIFY(notes.contains(u"1-5"_s));
        QFile index(m_dir->filePath(u"data/notes.json"_s));
        QVERIFY(index.open(QIODevice::ReadOnly));
        QVERIFY(!index.readAll().contains("\"onPhone\":false"));
    }

    void writesPrivateReadableFiles()
    {
        NotesStore notes = store();
        QVERIFY(notes.save(note(u"1-5"_s, u"Plan: a/b"_s)));
        QCOMPARE(folders(), QStringList{u"2025-12-24 1000 Plan a b"_s});
        const QString path = m_dir->filePath(u"notes/2025-12-24 1000 Plan a b/note.md"_s);
        QFile file(path);
        QVERIFY(file.open(QIODevice::ReadOnly));
        const QString text = QString::fromUtf8(file.readAll());
        QVERIFY(text.startsWith(u"# Plan: a/b\n"_s));
        QVERIFY(text.contains(u"**Priya** 01:01"_s));
        const auto others = QFileDevice::ReadGroup | QFileDevice::ReadOther;
        QVERIFY(!(QFileInfo(path).permissions() & others));
        QVERIFY(!(QFileInfo(m_dir->filePath(u"data/notes.json"_s)).permissions() & others));
        QCOMPARE(notes.entries().constFirst().excerpt, u"Ship the panel Buy tea"_s);
    }

    void followsANewTitle()
    {
        NotesStore notes = store();
        QVERIFY(notes.save(note(u"1-5"_s, u"Old"_s)));
        write(notes.partialAudio(u"1-5"_s), "sound");
        QVERIFY(notes.finishAudio(u"1-5"_s));
        QVERIFY(notes.save(note(u"1-5"_s, u"New"_s, u"r2"_s)));
        QCOMPARE(folders(), QStringList{u"2025-12-24 1000 New"_s});
        QVERIFY(QFile::exists(m_dir->filePath(u"notes/2025-12-24 1000 New/audio.wav"_s)));
        QVERIFY(notes.compare(phone(u"1-5"_s, u"r2"_s, 5)).audio.isEmpty());
        QCOMPARE(notes.compare(phone(u"1-5"_s, u"r2"_s, 6)).audio, QStringList{u"1-5"_s});
    }

    void keepsNotesApart()
    {
        NotesStore notes = store();
        QVERIFY(notes.save(note(u"1-5"_s, u"Same"_s)));
        QVERIFY(notes.save(note(u"2-5"_s, u"Same"_s)));
        QCOMPARE(folders().size(), 2);
        QVERIFY(notes.save(note(u"2-5"_s, u"Same"_s, u"r2"_s)));
        QCOMPARE(folders().size(), 2);
        // Titles that would leave the folder or hide in it
        QVERIFY(notes.save(note(u"3-5"_s, u"../../.."_s)));
        QCOMPARE(folders().size(), 3);
    }

    void keepsWhatWasDeletedOnThePhone()
    {
        NotesStore notes = store();
        QVERIFY(notes.save(note(u"1-5"_s, u"Plan"_s)));
        notes.compare({});
        QCOMPARE(folders().size(), 1);
        QVERIFY(!store().entries().constFirst().onPhone);
        QCOMPARE(store().keys(), QStringList{u"1-5"_s}); // so the phone can still say that it is diary now
    }

    void removesWhatWentIntoTheDiary()
    {
        NotesStore notes = store();
        QVERIFY(notes.save(note(u"1-5"_s, u"Private"_s)));
        QVERIFY(notes.save(note(u"2-6"_s, u"Mixed"_s)));
        write(notes.partialAudio(u"1-5"_s), "sound");
        const QString mine = m_dir->filePath(u"notes/2025-12-24 1000 Mixed/mine.txt"_s);
        write(mine, "x");
        notes.remove(u"1-5"_s);
        notes.remove(u"2-6"_s);
        notes.remove(u"9-9"_s);
        QCOMPARE(folders(), QStringList{u"2025-12-24 1000 Mixed"_s});
        QCOMPARE(QDir(QFileInfo(mine).path()).entryList(QDir::Files | QDir::Hidden), QStringList{u"mine.txt"_s});
        QVERIFY(store().entries().isEmpty());
        QFile index(m_dir->filePath(u"data/notes.json"_s));
        QVERIFY(index.open(QIODevice::ReadOnly));
        QVERIFY(!index.readAll().contains("Private"));
    }

    void copiesAgainWhatWasDeletedHere()
    {
        NotesStore notes = store();
        QVERIFY(notes.save(note(u"1-5"_s, u"Plan"_s)));
        QVERIFY(QDir(m_dir->filePath(u"notes/2025-12-24 1000 Plan"_s)).removeRecursively());
        QCOMPARE(notes.compare(phone(u"1-5"_s)).notes, QStringList{u"1-5"_s});
    }

    void survivesABrokenIndex()
    {
        QDir().mkpath(m_dir->filePath(u"data"_s));
        write(m_dir->filePath(u"data/notes.json"_s), R"({"notes":[{"key":"1-5","directory":"../../etc"},{"key":"x"},7]})");
        QVERIFY(store().entries().isEmpty());
        write(m_dir->filePath(u"data/notes.json"_s), "not json");
        QVERIFY(store().entries().isEmpty());
    }
};

QTEST_GUILESS_MAIN(NotesStoreTest)

#include "notesstoretest.moc"
