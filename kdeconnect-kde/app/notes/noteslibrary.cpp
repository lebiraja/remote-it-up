/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "noteslibrary.h"

#include <QDateTime>
#include <QDesktopServices>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonDocument>
#include <QLocale>
#include <QRegularExpression>
#include <QUrl>

#include <algorithm>

using namespace Qt::StringLiterals;

NotesLibrary::NotesLibrary(QObject *parent)
    : NotesLibrary(NotesStore::defaultFolder(), NotesStore::defaultIndexFile(), parent)
{
}

NotesLibrary::NotesLibrary(const QString &folder, const QString &indexFile, QObject *parent)
    : QAbstractListModel(parent)
    , m_folder(folder)
    , m_indexFile(indexFile)
{
    // The index is replaced, not changed, so its folder is watched
    const QString directory = QFileInfo(indexFile).path();
    QDir().mkpath(directory);
    m_watcher.addPath(directory);
    m_soon.setSingleShot(true);
    m_soon.setInterval(100);
    connect(&m_watcher, &QFileSystemWatcher::directoryChanged, &m_soon, qOverload<>(&QTimer::start));
    connect(&m_soon, &QTimer::timeout, this, &NotesLibrary::reload);
    reload();
}

void NotesLibrary::reload()
{
    NotesStore store(m_folder, m_indexFile);
    m_all = store.entries();
    QFile file(m_indexFile);
    const QJsonObject index = file.open(QIODevice::ReadOnly) ? QJsonDocument::fromJson(file.readAll()).object() : QJsonObject();
    m_state = index["state"_L1].toString(u"idle"_s);
    m_waiting = index["waiting"_L1].toInt();
    filter();
}

QJsonObject NotesLibrary::read(const NotesStore::Entry &entry) const
{
    QFile file(m_folder + u'/' + entry.directory + u"/note.json"_s);
    return file.open(QIODevice::ReadOnly) ? QJsonDocument::fromJson(file.readAll()).object() : QJsonObject();
}

void NotesLibrary::filter()
{
    QList<NotesStore::Entry> shown;
    const QStringList words = m_query.toLower().split(u' ', Qt::SkipEmptyParts);
    for (const auto &entry : std::as_const(m_all)) {
        if (!words.isEmpty()) {
            QString &text = m_texts[entry.key + u' ' + entry.revision];
            if (text.isEmpty()) {
                text = NotesStore::toMarkdown(read(entry)).toLower();
            }
            if (!std::ranges::all_of(words, [&text](const QString &word) {
                    return text.contains(word);
                })) {
                continue;
            }
        }
        shown << entry;
    }
    const auto keys = [](const QList<NotesStore::Entry> &entries) {
        QStringList list;
        for (const auto &entry : entries) {
            list << entry.key;
        }
        return list;
    };
    // The same notes: keep the list where it is scrolled to
    if (keys(shown) == keys(m_shown)) {
        m_shown = shown;
        if (!m_shown.isEmpty()) {
            Q_EMIT dataChanged(index(0), index(m_shown.size() - 1));
        }
    } else {
        beginResetModel();
        m_shown = shown;
        endResetModel();
    }
    Q_EMIT reloaded();
}

void NotesLibrary::setQuery(const QString &query)
{
    if (query != m_query) {
        m_query = query;
        filter();
        Q_EMIT queryChanged();
    }
}

int NotesLibrary::rowCount(const QModelIndex &parent) const
{
    return parent.isValid() ? 0 : m_shown.size();
}

int NotesLibrary::count() const
{
    return m_shown.size();
}

int NotesLibrary::total() const
{
    return m_all.size();
}

QString NotesLibrary::state() const
{
    return m_state;
}

int NotesLibrary::waiting() const
{
    return m_waiting;
}

QHash<int, QByteArray> NotesLibrary::roleNames() const
{
    return {{KeyRole, "key"}, {TitleRole, "title"}, {WhenRole, "when"}, {DayRole, "day"},
            {LengthRole, "length"}, {ExcerptRole, "excerpt"}, {StatusRole, "status"}, {OnPhoneRole, "onPhone"}};
}

QVariant NotesLibrary::data(const QModelIndex &index, int role) const
{
    if (!checkIndex(index, CheckIndexOption::IndexIsValid)) {
        return {};
    }
    const auto &entry = m_shown[index.row()];
    const QDateTime when = QDateTime::fromMSecsSinceEpoch(entry.createdAt);
    switch (role) {
    case KeyRole:
        return entry.key;
    case TitleRole:
        return entry.title;
    case WhenRole:
        return QLocale().toString(when.time(), QLocale::ShortFormat);
    case DayRole: {
        const qint64 ago = when.date().daysTo(QDate::currentDate());
        return ago == 0 ? u"Today"_s : ago == 1 ? u"Yesterday"_s : when.date().toString(when.date().year() == QDate::currentDate().year() ? u"ddd d MMMM"_s : u"d MMMM yyyy"_s);
    }
    case LengthRole:
        return clock(entry.durationMs);
    case ExcerptRole:
        return entry.excerpt;
    case StatusRole:
        return entry.status;
    case OnPhoneRole:
        return entry.onPhone;
    default:
        return {};
    }
}

QVariantMap NotesLibrary::note(const QString &key) const
{
    const auto entry = std::ranges::find(m_all, key, &NotesStore::Entry::key);
    if (entry == m_all.end()) {
        return {};
    }
    QVariantMap note = read(*entry).toVariantMap();
    // A picture in Markdown could make the app load something from the internet
    static const QRegularExpression headings(u"^#{1,6}\\s"_s, QRegularExpression::MultilineOption);
    note[u"summary"_s] = note[u"summary"_s].toString().replace(u"!["_s, u"["_s).replace(headings, u"#### "_s);
    const QString audio = m_folder + u'/' + entry->directory + u"/audio.wav"_s;
    note[u"audio"_s] = QFile::exists(audio) ? QUrl::fromLocalFile(audio) : QUrl();
    note[u"onPhone"_s] = entry->onPhone;
    const QDateTime when = QDateTime::fromMSecsSinceEpoch(entry->createdAt);
    note[u"when"_s] = QString(when.toString(u"dddd d MMMM yyyy, "_s) + QLocale().toString(when.time(), QLocale::ShortFormat));
    return note;
}

QString NotesLibrary::keyAt(int row) const
{
    return row >= 0 && row < m_shown.size() ? m_shown[row].key : QString();
}

QString NotesLibrary::titleOf(const QString &key) const
{
    const auto entry = std::ranges::find(m_all, key, &NotesStore::Entry::key);
    return entry == m_all.end() ? QString() : entry->title;
}

void NotesLibrary::openFolder(const QString &key) const
{
    const auto entry = std::ranges::find(m_all, key, &NotesStore::Entry::key);
    if (entry != m_all.end()) {
        QDesktopServices::openUrl(QUrl::fromLocalFile(m_folder + u'/' + entry->directory));
    }
}

QString NotesLibrary::clock(qint64 ms)
{
    const qint64 s = std::max<qint64>(0, ms) / 1000;
    const QString seconds = u"%1"_s.arg(s % 60, 2, 10, '0'_L1);
    return s >= 3600 ? u"%1:%2:%3"_s.arg(s / 3600).arg(s / 60 % 60, 2, 10, '0'_L1).arg(seconds) : u"%1:%2"_s.arg(s / 60).arg(seconds);
}

#include "moc_noteslibrary.cpp"
