/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "../app/notes/notestodos.h"
#include "../plugins/notes/notesstore.h"

#include <QFile>
#include <QFileInfo>
#include <QJsonDocument>
#include <QSignalSpy>
#include <QTemporaryDir>
#include <QTest>

using namespace Qt::StringLiterals;

class NotesTodosTest : public QObject
{
    Q_OBJECT

    std::unique_ptr<QTemporaryDir> m_dir;

    QString folder() const
    {
        return m_dir->filePath(u"notes"_s);
    }
    QString indexFile() const
    {
        return m_dir->filePath(u"data/notes.json"_s);
    }
    void save(const QString &key, const QString &summary, qint64 at) const
    {
        QVERIFY(NotesStore(folder(), indexFile())
                    .save({{u"key"_s, key}, {u"title"_s, QString(u"Note "_s + key)}, {u"revision"_s, u"r1"_s}, {u"createdAt"_s, at}, {u"status"_s, u"done"_s}, {u"summary"_s, summary}}));
    }
    static QStringList texts(const NotesTodos &todos)
    {
        QStringList list;
        for (int i = 0; i < todos.count(); ++i) {
            list << todos.data(todos.index(i), NotesTodos::TextRole).toString();
        }
        return list;
    }

private Q_SLOTS:
    void init()
    {
        m_dir = std::make_unique<QTemporaryDir>();
    }

    void finds_data()
    {
        QTest::addColumn<QString>("summary");
        QTest::addColumn<QStringList>("todos");
        QTest::newRow("meeting") << u"## Overview\nWe met.\n## Key points\n- A point\n## Action items\n- **Priya**: Book the hall by Friday\n- **Ravi**: Send `v2`\n## Decisions\n- Go"_s
                                 << QStringList{u"Priya: Book the hall by Friday"_s, u"Ravi: Send v2"_s};
        QTest::newRow("memo") << u"I need tea.\n\n## To do\n- Buy tea\n- Buy tea\n- Call Priya"_s << QStringList{u"Buy tea"_s, u"Call Priya"_s};
        QTest::newRow("bold heading, numbers and boxes") << u"**Action Items:**\n1. One\n2) Two\n* [ ] Three\n**Decisions**\n- Four"_s
                                                         << QStringList{u"One"_s, u"Two"_s, u"Three"_s};
        QTest::newRow("none") << u"## Action items\n- None.\n- No action items were given"_s << QStringList{};
        QTest::newRow("starts like none") << u"## Action items\n- None of the invoices are paid, so chase the client"_s
                                          << QStringList{u"None of the invoices are paid, so chase the client"_s};
        QTest::newRow("no list") << u"## Overview\n- Not a task"_s << QStringList{};
        QTest::newRow("empty") << QString() << QStringList{};
    }
    void finds()
    {
        QFETCH(QString, summary);
        QFETCH(QStringList, todos);
        QCOMPARE(NotesStore::todos(summary), todos);
    }

    void readsOldCopies()
    {
        save(u"1-5"_s, u"## To do\n- Buy tea"_s, 5);
        QFile file(indexFile());
        QVERIFY(file.open(QIODevice::ReadWrite));
        QJsonObject index = QJsonDocument::fromJson(file.readAll()).object();
        QJsonArray notes = index["notes"_L1].toArray();
        QJsonObject note = notes[0].toObject();
        QVERIFY(note.contains("todos"_L1));
        note.remove("todos"_L1);
        notes[0] = note;
        index["notes"_L1] = notes;
        file.resize(0);
        file.seek(0);
        file.write(QJsonDocument(index).toJson());
        file.close();
        QCOMPARE(texts(NotesTodos(folder(), indexFile())), QStringList{u"Buy tea"_s});
    }

    void ticks()
    {
        save(u"1-5"_s, u"## To do\n- Old one"_s, 5);
        save(u"2-9"_s, u"## To do\n- First\n- Second"_s, 9);
        NotesTodos todos(folder(), indexFile());
        QCOMPARE(texts(todos), (QStringList{u"First"_s, u"Second"_s, u"Old one"_s}));
        QCOMPARE(todos.data(todos.index(2), NotesTodos::NoteRole).toString(), u"Note 1-5"_s);

        QSignalSpy resets(&todos, &QAbstractItemModel::modelReset);
        QVERIFY(todos.setDone(1, true));
        // It stays in place, so that a wrong click can be taken back
        QCOMPARE(todos.count(), 3);
        QCOMPARE(resets.count(), 0);
        QCOMPARE(todos.open(), 2);
        QVERIFY(todos.data(todos.index(1), NotesTodos::DoneRole).toBool());

        QCOMPARE(texts(NotesTodos(folder(), indexFile())), (QStringList{u"First"_s, u"Old one"_s}));
        todos.tidy();
        QCOMPARE(texts(todos), (QStringList{u"First"_s, u"Old one"_s}));
        todos.setShowDone(true);
        QCOMPARE(todos.count(), 3);
        QVERIFY(todos.setDone(1, false));
        QCOMPARE(todos.open(), 3);
        QVERIFY(!todos.setDone(7, true));
        QVERIFY(!todos.setDone(-1, true));
    }

    void keepsWhatTheWidgetTicked()
    {
        save(u"2-9"_s, u"## To do\n- First\n- Second"_s, 9);
        NotesTodos app(folder(), indexFile());
        NotesTodos widget(folder(), indexFile());
        QVERIFY(widget.setDone(0, true));
        QVERIFY(app.setDone(1, true));
        QCOMPARE(NotesTodos(folder(), indexFile()).open(), 0);
        QTRY_COMPARE(widget.open(), 0); // Follows the file
    }

    void keepsTicksWhenTheSummaryIsWrittenAgain()
    {
        save(u"2-9"_s, u"## To do\n- First\n- Second"_s, 9);
        QVERIFY(NotesTodos(folder(), indexFile()).setDone(0, true));
        save(u"2-9"_s, u"## To do\n- Third\n- First"_s, 9);
        QCOMPARE(texts(NotesTodos(folder(), indexFile())), QStringList{u"Third"_s});
    }

    void ticksFileIsPrivateAndHoldsNoText()
    {
        save(u"2-9"_s, u"## To do\n- Secret plan"_s, 9);
        QVERIFY(NotesTodos(folder(), indexFile()).setDone(0, true));
        QFile file(m_dir->filePath(u"data/todos-done.json"_s));
        QVERIFY(file.open(QIODevice::ReadOnly));
        const QByteArray data = file.readAll();
        QVERIFY(!data.contains("Secret"));
        QVERIFY(data.contains("2-9/"));
        QVERIFY(!(QFileInfo(file).permissions() & (QFileDevice::ReadGroup | QFileDevice::ReadOther | QFileDevice::WriteGroup | QFileDevice::WriteOther)));
    }

    void brokenFileIsNothingDone()
    {
        save(u"2-9"_s, u"## To do\n- First"_s, 9);
        QFile file(m_dir->filePath(u"data/todos-done.json"_s));
        QVERIFY(file.open(QIODevice::WriteOnly));
        file.write("{\"done\": 7");
        file.close();
        QCOMPARE(NotesTodos(folder(), indexFile()).open(), 1);
    }
};

QTEST_GUILESS_MAIN(NotesTodosTest)

#include "notestodostest.moc"
