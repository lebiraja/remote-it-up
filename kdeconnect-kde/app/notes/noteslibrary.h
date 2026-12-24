/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QAbstractListModel>
#include <QFileSystemWatcher>
#include <QTimer>
#include <QVariantMap>
#include <QtQml/qqmlregistration.h>

#include "../../plugins/notes/notesstore.h"

/** The notes copied from the phone, newest first. Reads the files, so it works without the phone. */
class NotesLibrary : public QAbstractListModel
{
    Q_OBJECT
    QML_ELEMENT
    /** Shows only notes with all these words in the title, the summary or the transcript */
    Q_PROPERTY(QString query MEMBER m_query WRITE setQuery NOTIFY queryChanged)
    /** Number of notes, whatever the query */
    Q_PROPERTY(int total READ total NOTIFY reloaded)
    /** See NotesStore::setState() */
    Q_PROPERTY(QString state READ state NOTIFY reloaded)
    Q_PROPERTY(int waiting READ waiting NOTIFY reloaded)
    Q_PROPERTY(int count READ count NOTIFY reloaded)

public:
    enum Role { KeyRole = Qt::UserRole, TitleRole, WhenRole, DayRole, LengthRole, ExcerptRole, StatusRole, OnPhoneRole };

    explicit NotesLibrary(QObject *parent = nullptr);
    /** For tests */
    NotesLibrary(const QString &folder, const QString &indexFile, QObject *parent = nullptr);

    int rowCount(const QModelIndex &parent = {}) const override;
    QVariant data(const QModelIndex &index, int role) const override;
    QHash<int, QByteArray> roleNames() const override;

    void setQuery(const QString &query);
    int total() const;
    int count() const;
    QString state() const;
    int waiting() const;

    /** Everything about one note, or an empty map. "segments" is the transcript, "audio" a URL or empty. */
    Q_INVOKABLE QVariantMap note(const QString &key) const;
    Q_INVOKABLE QString keyAt(int row) const;
    Q_INVOKABLE QString titleOf(const QString &key) const;
    Q_INVOKABLE void openFolder(const QString &key) const;
    /** 65000 becomes "1:05" */
    Q_INVOKABLE static QString clock(qint64 ms);

Q_SIGNALS:
    void queryChanged();
    void reloaded();

private:
    void reload();
    void filter();
    QJsonObject read(const NotesStore::Entry &entry) const;

    const QString m_folder;
    const QString m_indexFile;
    QList<NotesStore::Entry> m_all;
    QList<NotesStore::Entry> m_shown;
    QString m_query;
    QString m_state;
    int m_waiting = 0;
    /** Lower-case text of each note by key and revision, filled by the first search */
    QHash<QString, QString> m_texts;
    QFileSystemWatcher m_watcher;
    QTimer m_soon;
};
