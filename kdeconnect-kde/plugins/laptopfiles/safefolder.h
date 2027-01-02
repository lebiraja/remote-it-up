/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QFile>
#include <QString>

#include <memory>

/**
 * The only way the phone's paths reach the disk. The kernel resolves them below the folder
 * (openat2), so a link or ".." cannot lead out, also not if it is swapped in the meantime.
 */
class SafeFolder
{
public:
    explicit SafeFolder(const QString &folder);

    /** Opens a file for reading, or null. @p path is relative with "/" between the names. */
    std::unique_ptr<QFile> openFile(const QString &path) const;

    /** A file descriptor of a folder for fdopendir(), or -1. The caller closes it. */
    int openFolder(const QString &path) const;

    /** Whether the phone may name it at all: no hidden names, no "..", nothing absolute. */
    static bool isAllowed(const QString &path);

private:
    int open(const QString &path, int flags) const;
    QString m_folder;
};
