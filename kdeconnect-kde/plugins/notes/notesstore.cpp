/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "notesstore.h"

#include <QCryptographicHash>
#include <QDateTime>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonDocument>
#include <QRegularExpression>
#include <QSaveFile>
#include <QSet>
#include <QStandardPaths>

#include <algorithm>

using namespace Qt::StringLiterals;

namespace
{
const QString AUDIO = u"audio.wav"_s;
constexpr auto PRIVATE_FILE = QFileDevice::ReadOwner | QFileDevice::WriteOwner;
constexpr auto PRIVATE_FOLDER = PRIVATE_FILE | QFileDevice::ExeOwner;

bool write(const QString &path, const QByteArray &data)
{
    QSaveFile file(path);
    if (!file.open(QIODevice::WriteOnly)) {
        return false;
    }
    file.setPermissions(PRIVATE_FILE);
    file.write(data);
    return file.commit();
}

/** Never follows a name out of the notes folder, whatever the index says. */
bool isPlainName(const QString &name)
{
    return !name.isEmpty() && !name.startsWith(u'.') && !name.contains(u'/');
}

QString clock(qint64 ms)
{
    const qint64 s = ms / 1000;
    const QString rest = u"%1:%2"_s.arg(s / 60 % 60, 2, 10, '0'_L1).arg(s % 60, 2, 10, '0'_L1);
    return s >= 3600 ? QString::number(s / 3600) + u':' + rest : rest;
}
}

NotesStore::NotesStore(const QString &folder, const QString &indexFile)
    : m_folder(folder)
    , m_indexFile(indexFile)
{
    load();
}

QString NotesStore::defaultFolder()
{
    return QStandardPaths::writableLocation(QStandardPaths::DocumentsLocation) + u"/Edge Notes"_s;
}

QString NotesStore::defaultIndexFile()
{
    return QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation) + u"/remote-it-up/notes.json"_s;
}

bool NotesStore::isKey(const QString &key)
{
    static const QRegularExpression pattern(u"\\A[0-9]{1,18}-[0-9]{1,18}\\z"_s);
    return pattern.match(key).hasMatch();
}

QList<NotesStore::Entry> NotesStore::entries() const
{
    QList<Entry> all = m_entries.values();
    std::stable_sort(all.begin(), all.end(), [](const Entry &a, const Entry &b) {
        return a.createdAt > b.createdAt;
    });
    return all;
}

QStringList NotesStore::keys() const
{
    return m_entries.keys();
}

QString NotesStore::path(const Entry &entry) const
{
    return m_folder + u'/' + entry.directory;
}

void NotesStore::load()
{
    m_entries.clear();
    QFile file(m_indexFile);
    if (!file.open(QIODevice::ReadOnly)) {
        return;
    }
    const QJsonObject index = QJsonDocument::fromJson(file.readAll()).object();
    m_state = index["state"_L1].toString(u"idle"_s);
    m_waiting = index["waiting"_L1].toInt();
    const QJsonArray notes = index["notes"_L1].toArray();
    for (const QJsonValue &value : notes) {
        const QJsonObject note = value.toObject();
        Entry entry;
        entry.key = note["key"_L1].toString();
        entry.revision = note["revision"_L1].toString();
        entry.title = note["title"_L1].toString();
        entry.status = note["status"_L1].toString();
        entry.excerpt = note["excerpt"_L1].toString();
        entry.directory = note["directory"_L1].toString();
        entry.createdAt = note["createdAt"_L1].toInteger();
        entry.durationMs = note["durationMs"_L1].toInteger();
        entry.audioBytes = note["audioBytes"_L1].toInteger();
        entry.onPhone = note["onPhone"_L1].toBool(true);
        if (isKey(entry.key) && isPlainName(entry.directory) && QFile::exists(path(entry) + u"/note.json"_s)) {
            if (note.contains("todos"_L1)) {
                const QJsonArray todos = note["todos"_L1].toArray();
                for (const QJsonValue &todo : todos) {
                    entry.todos << todo["text"_L1].toString();
                }
            } else if (QFile text(path(entry) + u"/note.json"_s); text.open(QIODevice::ReadOnly)) {
                // Copied by a version that did not look for tasks
                entry.todos = todos(QJsonDocument::fromJson(text.readAll())["summary"_L1].toString());
            }
            m_entries.insert(entry.key, entry);
        }
    }
}

bool NotesStore::writeIndex() const
{
    QJsonArray notes;
    const auto all = entries();
    for (const Entry &entry : all) {
        QJsonArray todos;
        for (const QString &text : entry.todos) {
            todos << QJsonObject{{u"id"_s, todoId(entry.key, text)}, {u"text"_s, text}};
        }
        notes << QJsonObject{
            {u"key"_s, entry.key},
            {u"revision"_s, entry.revision},
            {u"title"_s, entry.title},
            {u"status"_s, entry.status},
            {u"excerpt"_s, entry.excerpt},
            {u"todos"_s, todos},
            {u"directory"_s, entry.directory},
            {u"createdAt"_s, entry.createdAt},
            {u"durationMs"_s, entry.durationMs},
            {u"audioBytes"_s, entry.audioBytes},
            {u"onPhone"_s, entry.onPhone},
        };
    }
    const QJsonObject index{{u"folder"_s, m_folder}, {u"state"_s, m_state}, {u"waiting"_s, m_waiting}, {u"notes"_s, notes}};
    QDir().mkpath(QFileInfo(m_indexFile).path());
    return write(m_indexFile, QJsonDocument(index).toJson(QJsonDocument::Compact));
}

NotesStore::Wanted NotesStore::compare(const QJsonArray &phone)
{
    load();
    Wanted wanted;
    QSet<QString> onPhone;
    for (const QJsonValue &value : phone) {
        const QJsonObject note = value.toObject();
        const QString key = note["key"_L1].toString();
        if (!isKey(key) || onPhone.contains(key)) {
            continue;
        }
        onPhone << key;
        if (note["status"_L1].toString() != "done"_L1) {
            continue; // Copied when it is finished. An older copy stays as it is until then.
        }
        const auto entry = m_entries.constFind(key);
        if (entry == m_entries.constEnd() || entry->revision != note["revision"_L1].toString()) {
            wanted.notes << key;
        }
        const qint64 audioBytes = note["audioBytes"_L1].toInteger();
        const QFileInfo audio(entry == m_entries.constEnd() ? QString() : path(*entry) + u'/' + AUDIO);
        if (audioBytes > 0 && (!audio.exists() || audio.size() != audioBytes)) {
            wanted.audio << key;
        }
    }
    for (Entry &entry : m_entries) {
        entry.onPhone = onPhone.contains(entry.key);
    }
    writeIndex();
    return wanted;
}

QString NotesStore::directoryFor(const Entry &entry) const
{
    static const QRegularExpression unsafe(u"[/\\\\:*?\"<>|\\x00-\\x1f]+"_s);
    static const QRegularExpression spaces(u"\\s+"_s);
    QString title = entry.title;
    title = title.replace(unsafe, u" "_s).replace(spaces, u" "_s).trimmed().left(60).trimmed();
    const QString name = QDateTime::fromMSecsSinceEpoch(entry.createdAt).toString(u"yyyy-MM-dd HHmm"_s) + (title.isEmpty() ? QString() : u' ' + title);
    const auto taken = [this, &entry](const QString &directory) {
        return directory != entry.directory && QFile::exists(m_folder + u'/' + directory);
    };
    return taken(name) ? name + u" ("_s + entry.key.section(u'-', 0, 0) + u')' : name;
}

bool NotesStore::save(const QJsonObject &note)
{
    const QString key = note["key"_L1].toString();
    if (!isKey(key)) {
        return false;
    }
    Entry entry = m_entries.value(key);
    entry.key = key;
    entry.title = note["title"_L1].toString();
    entry.createdAt = note["createdAt"_L1].toInteger();
    entry.durationMs = note["durationMs"_L1].toInteger();
    entry.status = note["status"_L1].toString();
    entry.excerpt = excerpt(note);
    entry.todos = todos(note["summary"_L1].toString());
    entry.onPhone = true;

    const QString wanted = directoryFor(entry);
    if (!QDir().mkpath(m_folder)) {
        return false;
    }
    QFile::setPermissions(m_folder, PRIVATE_FOLDER);
    // Follow a new title. If that fails the note stays where it is.
    if (entry.directory.isEmpty() || (entry.directory != wanted && QDir(m_folder).rename(entry.directory, wanted))) {
        entry.directory = wanted;
    }
    if (!QDir().mkpath(path(entry))) {
        return false;
    }
    QFile::setPermissions(path(entry), PRIVATE_FOLDER);
    // The revision counts only once everything is written, so a failure is tried again
    const bool written = write(path(entry) + u"/note.md"_s, toMarkdown(note).toUtf8())
        && write(path(entry) + u"/note.json"_s, QJsonDocument(note).toJson(QJsonDocument::Indented));
    entry.revision = written ? note["revision"_L1].toString() : QString();
    m_entries.insert(key, entry);
    return writeIndex() && written;
}

QString NotesStore::partialAudio(const QString &key) const
{
    const auto entry = m_entries.constFind(key);
    return entry == m_entries.constEnd() ? QString() : path(*entry) + u"/.audio.part"_s;
}

bool NotesStore::finishAudio(const QString &key)
{
    const auto entry = m_entries.find(key);
    if (entry == m_entries.end()) {
        return false;
    }
    const QString part = partialAudio(key);
    const QString audio = path(*entry) + u'/' + AUDIO;
    QFile::setPermissions(part, PRIVATE_FILE);
    if (!QFile::exists(part) || (QFile::exists(audio) && !QFile::remove(audio)) || !QFile::rename(part, audio)) {
        return false;
    }
    entry->audioBytes = QFileInfo(audio).size();
    return writeIndex();
}

void NotesStore::remove(const QString &key)
{
    const auto entry = m_entries.constFind(key);
    if (entry == m_entries.constEnd() || !isPlainName(entry->directory)) {
        return;
    }
    // Only our own files: anything Lebi added to the folder stays
    QDir directory(path(*entry));
    for (const QString &name : {u"note.md"_s, u"note.json"_s, AUDIO, u".audio.part"_s}) {
        directory.remove(name);
    }
    QDir(m_folder).rmdir(entry->directory);
    m_entries.erase(entry);
    writeIndex();
}

void NotesStore::setState(const QString &state, int waiting)
{
    if (state != m_state || waiting != m_waiting) {
        m_state = state;
        m_waiting = waiting;
        writeIndex();
    }
}

QString NotesStore::toMarkdown(const QJsonObject &note)
{
    QString text = u"# "_s + note["title"_L1].toString() + u"\n\n"_s
        + QDateTime::fromMSecsSinceEpoch(note["createdAt"_L1].toInteger()).toString(u"d MMMM yyyy, HH:mm"_s) + u" · "_s
        + clock(note["durationMs"_L1].toInteger()) + u"\n\n"_s;
    const QString summary = note["summary"_L1].toString().trimmed();
    if (!summary.isEmpty()) {
        text += summary + u"\n\n"_s;
    }
    const QJsonArray segments = note["segments"_L1].toArray();
    if (!segments.isEmpty()) {
        text += u"## Transcript\n\n"_s;
        for (const QJsonValue &value : segments) {
            const QJsonObject segment = value.toObject();
            text += u"**"_s + segment["speaker"_L1].toString(u"Unknown"_s) + u"** "_s + clock(segment["start"_L1].toInteger()) + u"  \n"_s
                + segment["text"_L1].toString().trimmed() + u"\n\n"_s;
        }
    }
    return text;
}

QStringList NotesStore::todos(const QString &summary)
{
    // The headings are the ones Edge Notes asks its model for. A small model may write them in bold instead.
    static const QRegularExpression heading(u"^\\s*(?:#{1,6}\\s+(.+?)|\\*\\*([^*]+)\\*\\*:?)\\s*$"_s);
    static const QRegularExpression wanted(u"^(?:action items?|to[ -]?dos?|tasks)$"_s, QRegularExpression::CaseInsensitiveOption);
    static const QRegularExpression item(u"^\\s*(?:[-*+]|\\d+[.)])\\s+(?:\\[[ xX]\\]\\s+)?(.+)$"_s);
    static const QRegularExpression marks(u"\\*\\*|__|`"_s);
    static const QRegularExpression nothing(u"^(?:none|n/a|no (?:action items|tasks))\\b.{0,20}$"_s, QRegularExpression::CaseInsensitiveOption);
    QStringList found;
    bool inside = false;
    const auto lines = summary.split(u'\n');
    for (const QString &line : lines) {
        if (const auto match = heading.match(line); match.hasMatch()) {
            QString name = QString(match.captured(1) + match.captured(2)).remove(marks).trimmed();
            while (name.endsWith(u':')) {
                name.chop(1);
            }
            inside = wanted.match(name.trimmed()).hasMatch();
        } else if (inside) {
            const QString text = item.match(line).captured(1).remove(marks).simplified();
            if (!text.isEmpty() && !nothing.match(text).hasMatch() && !found.contains(text)) {
                found << text;
            }
        }
    }
    return found;
}

QString NotesStore::todoId(const QString &key, const QString &text)
{
    return key + u'/' + QString::fromLatin1(QCryptographicHash::hash(text.toUtf8(), QCryptographicHash::Sha256).toHex().first(16));
}

QString NotesStore::excerpt(const QJsonObject &note)
{
    static const QRegularExpression marks(u"^\\s*(?:[-*+]|\\d+\\.)\\s+(?:\\[[ xX]\\]\\s+)?|\\*\\*|__|`"_s);
    QStringList words;
    const auto lines = note["summary"_L1].toString().split(u'\n');
    for (const QString &line : lines) {
        if (!line.trimmed().isEmpty() && !line.trimmed().startsWith(u'#')) {
            words << QString(line).remove(marks).simplified();
        }
    }
    if (words.isEmpty()) {
        const QJsonArray segments = note["segments"_L1].toArray();
        for (qsizetype i = 0; i < std::min<qsizetype>(segments.size(), 5); ++i) {
            words << segments[i].toObject()["text"_L1].toString().simplified();
        }
    }
    const QString text = words.join(u' ');
    return text.size() > 200 ? text.left(199).trimmed() + u'…' : text;
}
