/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR
 * LicenseRef-KDE-Accepted-GPL
 */

#include "laptopfilesplugin.h"

#include <KLocalizedString>
#include <KPluginFactory>

#include <QCryptographicHash>
#include <QDir>
#include <QFileInfo>
#include <QFutureWatcher>
#include <QJsonValue>
#include <QPromise>
#include <QStandardPaths>

#include <algorithm>
#include <cerrno>
#include <dirent.h>
#include <fcntl.h>
#include <limits>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>
#include <vector>

#include "plugin_laptopfiles_debug.h"
#include "safefolder.h"

using namespace Qt::StringLiterals;

K_PLUGIN_CLASS_WITH_JSON(LaptopFilesPlugin, "kdeconnect_laptopfiles.json")

namespace
{
const auto requestType = u"kdeconnect.remoteitup.files.request"_s;
const auto responseType = u"kdeconnect.remoteitup.files"_s;
constexpr size_t listLimit = 2000;
constexpr int transferLimit = 2;

qint64 modifiedMs(const struct stat &info)
{
    return qint64(info.st_mtim.tv_sec) * 1000 + info.st_mtim.tv_nsec / 1000000;
}

bool sameFile(const struct stat &first, const struct stat &second)
{
    return first.st_dev == second.st_dev && first.st_ino == second.st_ino && first.st_size == second.st_size && first.st_mtim.tv_sec == second.st_mtim.tv_sec
        && first.st_mtim.tv_nsec == second.st_mtim.tv_nsec;
}

QString openError(int error)
{
    switch (error) {
    case ENOENT:
    case ENOTDIR:
        return u"not-found"_s;
    case ELOOP:
    case EXDEV:
        return u"not-allowed"_s;
    default:
        return u"unreadable"_s;
    }
}

struct Entry {
    QString name;
    bool folder;
    qint64 size;
    qint64 modified;
};

bool entryLess(const Entry &first, const Entry &second)
{
    if (first.folder != second.folder) {
        return first.folder;
    }
    const int order = first.name.compare(second.name, Qt::CaseInsensitive);
    return order == 0 ? first.name < second.name : order < 0;
}

struct HashResult {
    QByteArray hash;
    QString error;
};

HashResult hashFile(const SafeFolder &folder, const QString &path, const struct stat &original, const QPromise<HashResult> &promise)
{
    errno = 0;
    const auto file = folder.openFile(path);
    if (!file) {
        return {{}, openError(errno) == "unreadable"_L1 ? u"unreadable"_s : u"changed"_s};
    }
    struct stat current{};
    if (fstat(file->handle(), &current) != 0) {
        return {{}, u"unreadable"_s};
    }
    if (!sameFile(original, current)) {
        return {{}, u"changed"_s};
    }

    QCryptographicHash hash(QCryptographicHash::Sha256);
    QByteArray buffer(1024 * 1024, Qt::Uninitialized);
    qint64 remaining = original.st_size;
    while (remaining > 0 && !promise.isCanceled()) {
        const qint64 read = file->read(buffer.data(), qMin<qint64>(buffer.size(), remaining));
        if (read <= 0) {
            break;
        }
        hash.addData(QByteArrayView(buffer.constData(), read));
        remaining -= read;
    }
    if (promise.isCanceled()) {
        return {};
    }
    if (fstat(file->handle(), &current) != 0) {
        return {{}, u"unreadable"_s};
    }
    if (!sameFile(original, current)) {
        return {{}, u"changed"_s};
    }
    if (remaining != 0) {
        return {{}, u"unreadable"_s};
    }
    return {hash.result().toHex(), {}};
}

class Payload : public QIODevice
{
    Q_OBJECT

public:
    Payload(const QSharedPointer<QFile> &file, qint64 size)
        : m_file(file)
        , m_size(size)
    {
        QIODevice::open(ReadOnly | Unbuffered);
        QIODevice::seek(file->pos());
    }

    bool open(OpenMode) override
    {
        // An upload waiting for a connection may try to open a cancelled payload.
        return false;
    }

    qint64 size() const override
    {
        return m_size;
    }

    qint64 bytesAvailable() const override
    {
        return isOpen() ? QIODevice::bytesAvailable() : 0;
    }

    bool seek(qint64 pos) override
    {
        return isOpen() && pos >= 0 && pos <= m_size && m_file->seek(pos) && QIODevice::seek(pos);
    }

Q_SIGNALS:
    void readFailed();

protected:
    qint64 readData(char *data, qint64 maxSize) override
    {
        // The file may grow after its payload size has been announced.
        const qint64 toRead = qMin(maxSize, m_size - m_file->pos());
        if (toRead <= 0) {
            return 0;
        }
        const qint64 count = m_file->read(data, toRead);
        if (count <= 0) {
            Q_EMIT readFailed();
            return -1;
        }
        return count;
    }

    qint64 writeData(const char *, qint64) override
    {
        return -1;
    }

private:
    QSharedPointer<QFile> m_file;
    qint64 m_size;
};
} // namespace

struct LaptopFilesPlugin::Root {
    QString id;
    QString name;
    QString folder;
};

struct LaptopFilesPlugin::Transfer : QObject {
    using QObject::QObject;

    QVariantMap reply;
    struct stat original{};
    QSharedPointer<QFile> file;
    QWeakPointer<Payload> payload;
    QFutureWatcher<HashResult> hash;
    bool payloadFinished = false;
    bool active = true;
};

LaptopFilesPlugin::LaptopFilesPlugin(QObject *parent, const QVariantList &args)
    : KdeConnectPlugin(parent, args)
{
    m_hashPool.setMaxThreadCount(transferLimit);
}

LaptopFilesPlugin::~LaptopFilesPlugin()
{
    while (!m_transfers.isEmpty()) {
        stopTransfer(m_transfers.constBegin().key());
    }
}

QList<LaptopFilesPlugin::Root> LaptopFilesPlugin::offeredRoots() const
{
    const QVariantList defaults{u"downloads"_s, u"documents"_s, u"desktop"_s, u"pictures"_s};
    const QVariantList chosen = config()->getList(u"folders"_s, defaults);
    // getList uses its default for both a missing array and an empty array.
    if (config()->getInt(u"folders/size"_s, -1) == 0) {
        return {};
    }

    QList<Root> roots;
    const QString home = QDir::home().canonicalPath();
    const auto add = [&](const QString &id, QStandardPaths::StandardLocation location, const QString &name) {
        if (!chosen.contains(id)) {
            return;
        }
        const QString path = QStandardPaths::writableLocation(location);
        if (path.isEmpty() || !QFileInfo(path).isDir()) {
            return;
        }
        const QString canonical = QFileInfo(path).canonicalFilePath();
        if (!canonical.isEmpty() && canonical != home) {
            roots.append({id, name, canonical});
        }
    };
    add(u"downloads"_s, QStandardPaths::DownloadLocation, i18n("Downloads"));
    add(u"documents"_s, QStandardPaths::DocumentsLocation, i18n("Documents"));
    add(u"desktop"_s, QStandardPaths::DesktopLocation, i18n("Desktop"));
    add(u"pictures"_s, QStandardPaths::PicturesLocation, i18n("Pictures"));
    return roots;
}

void LaptopFilesPlugin::receivePacket(const NetworkPacket &np)
{
    if (np.type() != requestType) {
        return;
    }
    const QString action = np.get<QString>(u"action"_s);
    const QString id = np.get<QString>(u"transfer"_s);
    if (action == "cancel"_L1) {
        stopTransfer(id);
        return;
    }
    if (action != "roots"_L1 && action != "list"_L1 && action != "get"_L1) {
        return;
    }

    const QList<Root> roots = offeredRoots();
    if (action == "roots"_L1) {
        QVariantList items;
        for (const Root &root : roots) {
            items.append(QVariantMap{{u"id"_s, root.id}, {u"name"_s, root.name}});
        }
        NetworkPacket answer(responseType, {{u"state"_s, u"roots"_s}, {u"roots"_s, items}});
        sendPacket(answer);
        return;
    }

    const QString rootId = np.get<QString>(u"root"_s);
    const QString path = np.get<QString>(u"path"_s);
    const bool listing = action == "list"_L1;
    QVariantMap reply = listing ? QVariantMap{{u"root"_s, rootId}, {u"path"_s, path}} : QVariantMap{{u"transfer"_s, id}};
    const auto root = std::find_if(roots.cbegin(), roots.cend(), [&](const Root &entry) {
        return entry.id == rootId;
    });
    if (root == roots.cend() || !SafeFolder::isAllowed(path) || (!listing && (path.isEmpty() || id.isEmpty()))) {
        sendError(std::move(reply), u"not-allowed"_s);
        return;
    }

    const SafeFolder folder(root->folder);
    if (listing) {
        sendList(folder, path, std::move(reply));
    } else {
        startTransfer(folder, path, np, std::move(reply));
    }
}

void LaptopFilesPlugin::sendList(const SafeFolder &folder, const QString &path, QVariantMap reply)
{
    const int fd = folder.openFolder(path);
    if (fd < 0) {
        sendError(std::move(reply), openError(errno));
        return;
    }
    const auto closeDir = [](DIR *dir) {
        closedir(dir);
    };
    const std::unique_ptr<DIR, decltype(closeDir)> dir(fdopendir(fd), closeDir);
    if (!dir) {
        close(fd);
        sendError(std::move(reply), u"unreadable"_s);
        return;
    }

    std::vector<Entry> entries;
    entries.reserve(listLimit);
    bool more = false;
    while (true) {
        errno = 0;
        const dirent *item = readdir(dir.get());
        if (!item) {
            if (errno != 0) {
                sendError(std::move(reply), u"unreadable"_s);
                return;
            }
            break;
        }
        if (item->d_name[0] == '.') {
            continue;
        }
        const QByteArrayView bytes(item->d_name);
        const QString name = QString::fromUtf8(bytes);
        if (name.toUtf8() != bytes) {
            continue;
        }
        struct stat info{};
        if (fstatat(fd, item->d_name, &info, AT_SYMLINK_NOFOLLOW) != 0 || (!S_ISREG(info.st_mode) && !S_ISDIR(info.st_mode))) {
            continue;
        }
        Entry entry{name, S_ISDIR(info.st_mode), info.st_size, modifiedMs(info)};
        if (entries.size() == listLimit) {
            more = true;
            if (!entryLess(entry, entries.front())) {
                continue;
            }
            std::pop_heap(entries.begin(), entries.end(), entryLess);
            entries.pop_back();
        }
        entries.push_back(std::move(entry));
        std::push_heap(entries.begin(), entries.end(), entryLess);
    }
    std::sort_heap(entries.begin(), entries.end(), entryLess);

    QVariantList items;
    items.reserve(entries.size());
    for (const Entry &entry : entries) {
        items.append(QVariantMap{{u"name"_s, entry.name}, {u"folder"_s, entry.folder}, {u"size"_s, entry.size}, {u"modified"_s, entry.modified}});
    }
    reply.insert(u"state"_s, u"list"_s);
    reply.insert(u"entries"_s, items);
    reply.insert(u"more"_s, more);
    NetworkPacket answer(responseType, reply);
    sendPacket(answer);
}

void LaptopFilesPlugin::startTransfer(const SafeFolder &folder, const QString &path, const NetworkPacket &request, QVariantMap reply)
{
    const QString id = reply.value(u"transfer"_s).toString();
    if (m_transfers.size() >= transferLimit || m_transfers.contains(id)) {
        sendError(std::move(reply), u"busy"_s);
        return;
    }

    errno = 0;
    auto opened = folder.openFile(path);
    if (!opened) {
        sendError(std::move(reply), openError(errno));
        return;
    }
    const QSharedPointer<QFile> file(opened.release());
    struct stat original{};
    if (fstat(file->handle(), &original) != 0) {
        sendError(std::move(reply), u"unreadable"_s);
        return;
    }

    const auto number = [&request](const QString &key) {
        return QJsonValue::fromVariant(request.body().value(key)).toInteger(std::numeric_limits<qint64>::min());
    };
    const qint64 size = original.st_size;
    const qint64 modified = modifiedMs(original);
    const qint64 offset = number(u"offset"_s);
    if (offset < 0 || offset > size || (offset > 0 && (number(u"size"_s) != size || number(u"modified"_s) != modified))) {
        sendError(std::move(reply), u"changed"_s);
        return;
    }
    if (!file->seek(offset)) {
        sendError(std::move(reply), u"unreadable"_s);
        return;
    }

    auto *transfer = new Transfer(this);
    transfer->reply = reply;
    transfer->original = original;
    transfer->file = file;
    transfer->payloadFinished = offset == size;
    m_transfers.insert(id, transfer);

    reply.insert(u"state"_s, u"file"_s);
    reply.insert(u"size"_s, size);
    reply.insert(u"modified"_s, modified);
    reply.insert(u"offset"_s, offset);
    NetworkPacket answer(responseType, reply);
    if (offset < size) {
        const auto payload = QSharedPointer<Payload>::create(file, size);
        transfer->payload = payload;
        connect(payload.data(), &QIODevice::aboutToClose, transfer, [this, transfer, input = payload.data()] {
            transfer->payloadFinished = input->pos() == input->size();
            QMetaObject::invokeMethod(
                transfer,
                [this, transfer] {
                    finishTransfer(transfer, transfer->payloadFinished ? QString() : u"unreadable"_s);
                },
                Qt::QueuedConnection);
        });
        connect(
            payload.data(),
            &Payload::readFailed,
            transfer,
            [this, transfer] {
                finishTransfer(transfer, u"unreadable"_s);
            },
            Qt::QueuedConnection);
        connect(
            payload.data(),
            &QObject::destroyed,
            transfer,
            [this, transfer] {
                if (!transfer->payloadFinished) {
                    finishTransfer(transfer, u"unreadable"_s);
                }
            },
            Qt::QueuedConnection);
        answer.setPayload(payload, size - offset);
    }
    if (!sendPacket(answer)) {
        qCDebug(KDECONNECT_PLUGIN_LAPTOPFILES) << "Could not send file response";
        stopTransfer(id);
        return;
    }

    connect(&transfer->hash, &QFutureWatcher<HashResult>::finished, transfer, [this, transfer] {
        finishTransfer(transfer);
    });
    QPromise<HashResult> promise;
    transfer->hash.setFuture(promise.future());
    m_hashPool.start([folder, path, original, promise = std::move(promise)]() mutable {
        promise.start();
        if (!promise.isCanceled()) {
            promise.addResult(hashFile(folder, path, original, promise));
        }
        promise.finish();
    });
}

void LaptopFilesPlugin::stopTransfer(const QString &id)
{
    auto *transfer = m_transfers.take(id);
    if (!transfer) {
        return;
    }
    transfer->active = false;
    transfer->hash.disconnect(transfer);
    transfer->hash.cancel();
    if (const auto payload = transfer->payload.toStrongRef()) {
        payload->disconnect(transfer);
        payload->close();
    }
    transfer->file->close();
    transfer->deleteLater();
}

void LaptopFilesPlugin::finishTransfer(Transfer *transfer, QString reason)
{
    if (!transfer->active) {
        return;
    }
    HashResult result;
    const bool hashFinished = transfer->hash.isFinished();
    if (hashFinished) {
        result = transfer->hash.result();
        if (!result.error.isEmpty()) {
            reason = result.error;
        }
    }
    if (reason.isEmpty() && (!transfer->payloadFinished || !hashFinished)) {
        return;
    }

    struct stat current{};
    if (fstat(transfer->file->handle(), &current) == 0) {
        if (!sameFile(transfer->original, current)) {
            reason = u"changed"_s;
        }
    } else if (reason.isEmpty()) {
        reason = u"unreadable"_s;
    }
    QVariantMap reply = transfer->reply;
    stopTransfer(reply.value(u"transfer"_s).toString());
    if (!reason.isEmpty()) {
        sendError(std::move(reply), reason);
        return;
    }
    reply.insert(u"state"_s, u"done"_s);
    reply.insert(u"sha256"_s, QString::fromLatin1(result.hash));
    NetworkPacket answer(responseType, reply);
    sendPacket(answer);
}

void LaptopFilesPlugin::sendError(QVariantMap reply, const QString &reason)
{
    reply.insert(u"state"_s, u"error"_s);
    reply.insert(u"reason"_s, reason);
    NetworkPacket answer(responseType, reply);
    sendPacket(answer);
}

#include "laptopfilesplugin.moc"
#include "moc_laptopfilesplugin.cpp"
