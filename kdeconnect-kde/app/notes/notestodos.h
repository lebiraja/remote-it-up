/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QAbstractListModel>
#include <QFileSystemWatcher>
#include <QSet>
#include <QTimer>
#include <QtQml/qqmlregistration.h>

/**
 * The tasks in the copied notes, newest note first. Which ones are done is known only on the laptop, in
 * todos-done.json beside the index. The desktop widget changes that file too.
 */
class NotesTodos : public QAbstractListModel
{
    Q_OBJECT
    QML_ELEMENT
    /** Also lists what was done earlier. What is ticked while the page is open stays in the list either way. */
    Q_PROPERTY(bool showDone MEMBER m_showDone WRITE setShowDone NOTIFY reloaded)
    /** Tasks that are left */
    Q_PROPERTY(int open READ open NOTIFY reloaded)
    Q_PROPERTY(int total READ total NOTIFY reloaded)
    Q_PROPERTY(int count READ count NOTIFY reloaded)

public:
    enum Role { TextRole = Qt::UserRole, DoneRole, KeyRole, NoteRole };

    explicit NotesTodos(QObject *parent = nullptr);
    /** For tests */
    NotesTodos(const QString &folder, const QString &indexFile, QObject *parent = nullptr);

    int rowCount(const QModelIndex &parent = {}) const override;
    QVariant data(const QModelIndex &index, int role) const override;
    QHash<int, QByteArray> roleNames() const override;

    void setShowDone(bool show);
    int open() const;
    int total() const;
    int count() const;

    /** Returns false if it could not be saved. */
    Q_INVOKABLE bool setDone(int row, bool done);
    /** Forgets what was ticked just now, so that it leaves the list */
    Q_INVOKABLE void tidy();

Q_SIGNALS:
    void reloaded();

private:
    struct Todo {
        QString id;
        QString text;
        QString key;
        QString note;
    };
    void reload();
    void filter();
    void readDone();

    const QString m_folder;
    const QString m_indexFile;
    const QString m_doneFile;
    QList<Todo> m_all;
    QList<Todo> m_shown;
    QSet<QString> m_done;
    QSet<QString> m_justDone;
    bool m_showDone = false;
    QFileSystemWatcher m_watcher;
    QTimer m_soon;
};
