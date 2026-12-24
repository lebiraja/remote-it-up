/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "notesplugin.h"

#include <KPluginFactory>

#include <QDateTime>
#include <QFile>
#include <QHash>
#include <QJsonArray>
#include <QJsonObject>
#include <QStorageInfo>

#include <algorithm>
#include <chrono>

#include "plugin_notes_debug.h"
#include <core/device.h>
#include <core/filetransferjob.h>

K_PLUGIN_CLASS_WITH_JSON(NotesPlugin, "kdeconnect_notes.json")

using namespace Qt::StringLiterals;
using namespace std::chrono_literals;

namespace
{
/** Phones lose and find Wi-Fi often, and each list starts the notes app there. */
constexpr auto BETWEEN_CONNECTIONS = 10min;
constexpr auto SETTLE = 3s;
constexpr auto PATIENCE = 60s;
constexpr qint64 KEEP_FREE = 2LL * 1024 * 1024 * 1024;

QHash<QString, QDateTime> s_lastList;
}

NotesPlugin::NotesPlugin(QObject *parent, const QVariantList &args)
    : KdeConnectPlugin(parent, args)
    , m_store(NotesStore::defaultFolder(), NotesStore::defaultIndexFile())
{
    m_soon.setSingleShot(true);
    connect(&m_soon, &QTimer::timeout, this, &NotesPlugin::askForList);
    m_patience.setSingleShot(true);
    m_patience.setInterval(PATIENCE);
    connect(&m_patience, &QTimer::timeout, this, [this] {
        qCWarning(KDECONNECT_PLUGIN_NOTES) << "The phone did not answer" << m_current.want;
        m_queue.clear();
        m_current = {};
        m_store.setState(u"failed"_s);
    });
    // Left over from a crash
    m_store.setState(u"idle"_s);
}

NotesPlugin::~NotesPlugin()
{
    if (m_job) {
        m_job->disconnect(this);
        m_job->kill();
    }
    m_store.setState(u"idle"_s);
}

void NotesPlugin::connected()
{
    m_asked.clear();
    const QDateTime last = s_lastList.value(device()->id());
    std::chrono::milliseconds wait = SETTLE;
    if (last.isValid()) {
        wait = std::max<std::chrono::milliseconds>(wait, BETWEEN_CONNECTIONS - std::chrono::milliseconds(last.msecsTo(QDateTime::currentDateTimeUtc())));
    }
    if (m_current.want.isEmpty() && !m_soon.isActive()) {
        m_soon.start(wait);
    }
}

void NotesPlugin::askForList()
{
    m_soon.stop();
    if (!m_current.want.isEmpty()) {
        m_listAgain = true;
        return;
    }
    m_listAgain = false;
    m_failed = false;
    m_store.load();
    m_current = {u"list"_s, {}};
    send(m_current);
}

void NotesPlugin::send(const Request &request)
{
    NetworkPacket np(PACKET_TYPE_NOTES_REQUEST, {{u"want"_s, request.want}});
    if (request.key.isEmpty()) {
        np.set(u"held"_s, m_store.keys());
    } else {
        np.set(u"key"_s, request.key);
    }
    m_patience.start();
    sendPacket(np);
}

void NotesPlugin::next()
{
    m_patience.stop();
    m_current = {};
    while (!m_queue.isEmpty()) {
        const Request request = m_queue.takeFirst();
        if (request.want == "audio"_L1 && (!m_store.contains(request.key) || !onWifi() || !hasRoomFor(m_audioBytes.value(request.key)))) {
            continue;
        }
        m_store.setState(u"copying"_s, m_queue.size() + 1);
        m_current = request;
        send(request);
        return;
    }
    m_store.setState(m_failed ? u"failed"_s : u"idle"_s);
    if (m_listAgain) {
        m_soon.start(SETTLE);
    }
}

void NotesPlugin::receivePacket(const NetworkPacket &np)
{
    const QString kind = np.get<QString>(u"kind"_s);
    const QString key = np.get<QString>(u"key"_s);
    if (kind == "changed"_L1) {
        if (!m_current.want.isEmpty()) {
            m_listAgain = true;
        } else {
            // Not put off by more changes, or a long summary would hold everything back
            if (!m_soon.isActive() || m_soon.remainingTimeAsDuration() > SETTLE) {
                m_soon.start(SETTLE);
            }
        }
        return;
    }
    // Only what was asked for, so that a late answer cannot be taken for another
    if (kind == "list"_L1 && m_current.want == "list"_L1) {
        receiveList(np);
    } else if (kind == "note"_L1 && m_current.want == "note"_L1 && key == m_current.key) {
        if (!m_store.save(QJsonObject::fromVariantMap(np.body()))) {
            qCWarning(KDECONNECT_PLUGIN_NOTES) << "Could not save note" << key;
            m_failed = true;
        }
        next();
    } else if (kind == "audio"_L1 && m_current.want == "audio"_L1 && key == m_current.key && !m_job) {
        receiveAudio(np);
    } else if (kind == "gone"_L1 && key == m_current.key && !key.isEmpty() && !m_job) {
        // Deleted or moved to the diary a moment ago. The next list tells which.
        m_listAgain = true;
        next();
    }
}

void NotesPlugin::receiveList(const NetworkPacket &np)
{
    if (!np.get<bool>(u"ok"_s, false)) {
        const QString why = np.get<QString>(u"why"_s);
        m_patience.stop();
        m_current = {};
        m_store.setState(why == "missing"_L1 || why == "denied"_L1 ? why : u"failed"_s);
        return;
    }
    s_lastList[device()->id()] = QDateTime::currentDateTimeUtc();

    const auto withdrawn = np.get<QStringList>(u"withdrawn"_s);
    for (const QString &key : withdrawn) {
        m_store.remove(key);
    }
    const QJsonArray notes = QJsonArray::fromVariantList(np.get<QVariantList>(u"notes"_s));
    QHash<QString, QString> revisions;
    m_audioBytes.clear();
    for (const QJsonValue &note : notes) {
        m_audioBytes[note["key"_L1].toString()] = note["audioBytes"_L1].toInteger();
        revisions[note["key"_L1].toString()] = note["revision"_L1].toString();
    }
    const auto isNew = [this](const QString &what) {
        const bool known = m_asked.contains(what);
        m_asked << what;
        return !known;
    };
    const auto wanted = m_store.compare(notes);
    m_queue.clear();
    // All texts first: they are small
    for (const QString &key : wanted.notes) {
        if (isNew(u"note "_s + key + u' ' + revisions[key])) {
            m_queue << Request{u"note"_s, key};
        }
    }
    for (const QString &key : wanted.audio) {
        if (onWifi() && isNew(u"audio "_s + key + u' ' + QString::number(m_audioBytes[key]))) {
            m_queue << Request{u"audio"_s, key};
        }
    }
    next();
}

void NotesPlugin::receiveAudio(const NetworkPacket &np)
{
    const QString key = m_current.key;
    const QString part = m_store.partialAudio(key);
    if (!np.hasPayload() || part.isEmpty()) {
        m_failed = true;
        next();
        return;
    }
    // From here on the transfer itself reports success or failure
    m_patience.stop();
    QFile::remove(part);
    m_job = np.createPayloadTransferJob(QUrl::fromLocalFile(part));
    connect(m_job, &KJob::result, this, [this, key, part](KJob *job) {
        m_job = nullptr;
        if (job->error() || !m_store.finishAudio(key)) {
            qCWarning(KDECONNECT_PLUGIN_NOTES) << "Could not copy the recording of" << key << job->errorString();
            QFile::remove(part);
            m_failed = true;
        }
        // It may have been moved to the diary while it was on its way
        m_listAgain = m_listAgain || m_queue.isEmpty();
        next();
    });
    m_job->start();
}

bool NotesPlugin::onWifi() const
{
    const QStringList links = device()->activeProviderNames();
    return std::any_of(links.begin(), links.end(), [](const QString &name) {
        return name.contains("lan"_L1, Qt::CaseInsensitive);
    });
}

bool NotesPlugin::hasRoomFor(qint64 bytes) const
{
    QStorageInfo disk(m_store.folder());
    return disk.isValid() && disk.bytesAvailable() > bytes + KEEP_FREE;
}

#include "moc_notesplugin.cpp"
#include "notesplugin.moc"
