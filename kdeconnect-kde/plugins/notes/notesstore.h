/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QJsonArray>
#include <QJsonObject>
#include <QList>
#include <QMap>
#include <QString>
#include <QStringList>

/**
 * The laptop's copy of the notes, as ordinary files: one folder for each note, with the text as
 * note.md, the recording as audio.wav and everything as note.json.
 *
 * The index is what the app and the desktop widget read. See docs/API.md for its format.
 */
class NotesStore
{
public:
    struct Entry {
        QString key;
        QString revision;
        QString title;
        QString status;
        QString excerpt;
        /** The tasks in the summary, as plain text */
        QStringList todos;
        /** Name inside folder() */
        QString directory;
        qint64 createdAt = 0;
        qint64 durationMs = 0;
        qint64 audioBytes = 0;
        bool onPhone = true;
    };

    /** What has to be asked from the phone. */
    struct Wanted {
        QStringList notes;
        QStringList audio;
    };

    NotesStore(const QString &folder, const QString &indexFile);

    static QString defaultFolder();
    static QString defaultIndexFile();
    static bool isKey(const QString &key);

    QString folder() const
    {
        return m_folder;
    }

    /** Newest first */
    QList<Entry> entries() const;
    QStringList keys() const;
    bool contains(const QString &key) const
    {
        return m_entries.contains(key);
    }

    /** Reads the index. Notes whose folder was deleted on the laptop are forgotten, so they are copied again. */
    void load();

    /** Compares with the phone's list. Notes that are not on it any more are kept and marked. */
    Wanted compare(const QJsonArray &phone);

    /** Saves a note's text. Returns false if it is not a valid note or cannot be written. */
    bool save(const QJsonObject &note);

    /** Where to receive a recording. finishAudio() puts it in its place. */
    QString partialAudio(const QString &key) const;
    bool finishAudio(const QString &key);

    /** Deletes the copy for good: the note went into the diary. */
    void remove(const QString &key);

    /** "idle", "copying", "missing", "denied" or "failed", for the app and the widget */
    void setState(const QString &state, int waiting = 0);

    static QString toMarkdown(const QJsonObject &note);
    /** The first words of the summary, or of the transcript */
    static QString excerpt(const QJsonObject &note);
    /** The list under "Action items" or "To do" in a summary */
    static QStringList todos(const QString &summary);
    /** Stays the same while the text does. It does not contain the text, as it outlives the note. */
    static QString todoId(const QString &key, const QString &text);

private:
    bool writeIndex() const;
    QString path(const Entry &entry) const;
    QString directoryFor(const Entry &entry) const;

    const QString m_folder;
    const QString m_indexFile;
    QMap<QString, Entry> m_entries;
    QString m_state = QStringLiteral("idle");
    int m_waiting = 0;
};
