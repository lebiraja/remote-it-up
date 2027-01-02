/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "safefolder.h"

#include <fcntl.h>
#include <linux/openat2.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

SafeFolder::SafeFolder(const QString &folder)
    : m_folder(folder)
{
}

bool SafeFolder::isAllowed(const QString &path)
{
    if (path.isEmpty()) {
        return true; // the folder itself
    }
    if (path.contains(QChar(0)) || path.size() > 4096) {
        return false;
    }
    const auto names = QStringView(path).split(u'/');
    for (const auto &name : names) {
        // Also catches "", "." and "..", and with them absolute paths
        if (name.isEmpty() || name.startsWith(u'.')) {
            return false;
        }
    }
    return true;
}

int SafeFolder::open(const QString &path, int flags) const
{
    if (m_folder.isEmpty() || !isAllowed(path)) {
        return -1;
    }
    const int root = ::open(QFile::encodeName(m_folder).constData(), O_PATH | O_DIRECTORY | O_CLOEXEC);
    if (root < 0) {
        return -1;
    }
    open_how how{};
    how.flags = flags | O_RDONLY | O_CLOEXEC | O_NOCTTY;
    // Links are refused altogether: one inside the folder could still point to a hidden file there
    how.resolve = RESOLVE_BENEATH | RESOLVE_NO_SYMLINKS | RESOLVE_NO_MAGICLINKS;
    const QByteArray name = path.isEmpty() ? QByteArrayLiteral(".") : QFile::encodeName(path);
    const int fd = int(syscall(SYS_openat2, root, name.constData(), &how, sizeof(how)));
    close(root);
    return fd;
}

std::unique_ptr<QFile> SafeFolder::openFile(const QString &path) const
{
    if (path.isEmpty()) {
        return nullptr;
    }
    const int fd = open(path, O_NONBLOCK); // or opening a pipe would hang
    struct stat info{};
    if (fd < 0 || fstat(fd, &info) != 0 || !S_ISREG(info.st_mode)) {
        if (fd >= 0) {
            close(fd);
        }
        return nullptr;
    }
    auto file = std::make_unique<QFile>();
    if (!file->open(fd, QIODevice::ReadOnly, QFileDevice::AutoCloseHandle)) {
        close(fd);
        return nullptr;
    }
    return file;
}

int SafeFolder::openFolder(const QString &path) const
{
    return open(path, O_DIRECTORY);
}
