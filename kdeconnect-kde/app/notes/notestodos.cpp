/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "notestodos.h"

#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSaveFile>

#include <algorithm>

#include "../../plugins/notes/notesstore.h"

using namespace Qt::StringLiterals;

NotesTodos::NotesTodos(QObject *parent)
    : NotesTodos(NotesStore::defaultFolder(), NotesStore::defaultIndexFile(), parent)
{
}

NotesTodos::NotesTodos(const QString &folder, const QString &indexFile, QObject *parent)
    : QAbstractListModel(parent)
    , m_folder(folder)
    , m_indexFile(indexFile)
    , m_doneFile(QFileInfo(indexFile).path() + u"/todos-done.json"_s)
{
    // The files are replaced, not changed, so their folder is watched
    const QString directory = QFileInfo(indexFile).path();
    QDir().mkpath(directory);
    m_watcher.addPath(directory);
    m_soon.setSingleShot(true);
    m_soon.setInterval(100);
    connect(&m_watcher, &QFileSystemWatcher::directoryChanged, &m_soon, qOverload<>(&QTimer::start));
    connect(&m_soon, &QTimer::timeout, this, &NotesTodos::reload);
    reload();
}

void NotesTodos::readDone()
{
    m_done.clear();
    QFile file(m_doneFile);
    if (file.open(QIODevice::ReadOnly)) {
        const QJsonArray done = QJsonDocument::fromJson(file.readAll())["done"_L1].toArray();
        for (const QJsonValue &id : done) {
            m_done << id.toString();
        }
    }
}

void NotesTodos::reload()
{
    m_all.clear();
    const auto entries = NotesStore(m_folder, m_indexFile).entries();
    for (const auto &entry : entries) {
        for (const QString &text : entry.todos) {
            m_all << Todo{NotesStore::todoId(entry.key, text), text, entry.key, entry.title};
        }
    }
    readDone();
    filter();
}

void NotesTodos::filter()
{
    QList<Todo> shown;
    std::ranges::copy_if(m_all, std::back_inserter(shown), [this](const Todo &todo) {
        return m_showDone || !m_done.contains(todo.id) || m_justDone.contains(todo.id);
    });
    // The same tasks: keep the list where it is scrolled to
    if (std::ranges::equal(shown, m_shown, {}, &Todo::id, &Todo::id)) {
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

bool NotesTodos::setDone(int row, bool done)
{
    if (row < 0 || row >= m_shown.size()) {
        return false;
    }
    const QString id = m_shown[row].id;
    // The widget may have changed it a moment ago
    readDone();
    if (done) {
        m_done << id;
        m_justDone << id;
    } else {
        m_done.remove(id);
    }
    QStringList ids(m_done.cbegin(), m_done.cend());
    ids.sort();
    QSaveFile file(m_doneFile);
    bool saved = file.open(QIODevice::WriteOnly);
    if (saved) {
        file.setPermissions(QFileDevice::ReadOwner | QFileDevice::WriteOwner);
        file.write(QJsonDocument(QJsonObject{{u"done"_s, QJsonArray::fromStringList(ids)}}).toJson(QJsonDocument::Compact));
        saved = file.commit();
    }
    if (!saved) {
        readDone();
    }
    filter();
    return saved;
}

void NotesTodos::tidy()
{
    m_justDone.clear();
    filter();
}

void NotesTodos::setShowDone(bool show)
{
    if (show != m_showDone) {
        m_showDone = show;
        filter();
    }
}

int NotesTodos::open() const
{
    return std::ranges::count_if(m_all, [this](const Todo &todo) {
        return !m_done.contains(todo.id);
    });
}

int NotesTodos::total() const
{
    return m_all.size();
}

int NotesTodos::count() const
{
    return m_shown.size();
}

int NotesTodos::rowCount(const QModelIndex &parent) const
{
    return parent.isValid() ? 0 : m_shown.size();
}

QHash<int, QByteArray> NotesTodos::roleNames() const
{
    return {{TextRole, "text"}, {DoneRole, "done"}, {KeyRole, "key"}, {NoteRole, "note"}};
}

QVariant NotesTodos::data(const QModelIndex &index, int role) const
{
    if (!checkIndex(index, CheckIndexOption::IndexIsValid)) {
        return {};
    }
    const Todo &todo = m_shown[index.row()];
    switch (role) {
    case TextRole:
        return todo.text;
    case DoneRole:
        return m_done.contains(todo.id);
    case KeyRole:
        return todo.key;
    case NoteRole:
        return todo.note;
    default:
        return {};
    }
}

#include "moc_notestodos.cpp"
