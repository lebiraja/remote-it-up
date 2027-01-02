/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "awaylinkprovider.h"

#include <QDBusConnection>
#include <QDBusMessage>
#include <QDBusPendingCallWatcher>
#include <QDBusPendingReply>
#include <QDateTime>
#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLocalSocket>
#include <QSaveFile>
#include <QStandardPaths>

#include <chrono>

#include "awaydevicelink.h"
#include "awaydoor.h"
#include "core_debug.h"
#include "daemon.h"
#include "device.h"
#include "kdeconnectconfig.h"
#include "laptopstate.h"

using namespace Qt::StringLiterals;
using namespace std::chrono_literals;

static constexpr int MAX_LINE = 4096;
static constexpr auto SESSION = 4h;
static constexpr auto UNUSED = 11min; // the phone hangs up after 10 by itself
static constexpr auto RETURN = 60s;
static constexpr qint64 USE_BYTES = 4096; // between two reports of the carrier. Pings are less.
static constexpr int LOW_BATTERY = 20;
// Kept with the pairing, so that they go when the pairing goes
static const QString KEY_PROPERTY = u"awayKey"_s;
static const QString ENABLED_PROPERTY = u"awayEnabled"_s;
static const QString PATH = u"/modules/kdeconnect/away"_s;

static AwayLinkProvider *s_instance = nullptr;

AwayLinkProvider::AwayLinkProvider(bool test)
    : m_test(test)
    , m_folder(QStandardPaths::writableLocation(QStandardPaths::GenericConfigLocation) + u"/remote-it-up/away"_s)
    , m_laptop(new LaptopState(!test, this))
    , m_state(u"off"_s)
{
    s_instance = this;
    m_server.setSocketOptions(QLocalServer::UserAccessOption);
    connect(&m_server, &QLocalServer::newConnection, this, [this] {
        while (QLocalSocket *socket = m_server.nextPendingConnection()) {
            welcome(socket);
        }
    });
    m_sessionEnd.setSingleShot(true);
    connect(&m_sessionEnd, &QTimer::timeout, this, [this] {
        bye(u"time"_s);
        endSession();
    });
    m_return.setSingleShot(true);
    connect(&m_return, &QTimer::timeout, this, &AwayLinkProvider::endSession);
    connect(m_laptop, &LaptopState::changed, this, [this] {
        NetworkPacket np = m_laptop->packet();
        if (m_door) {
            m_door->tell(np);
        } else if (m_link) {
            m_link->sendPacket(np);
        }
        if (m_session && m_wasLocked && !m_laptop->locked()) {
            m_lockAfter = true;
        }
        stayAwake();
    });
}

AwayLinkProvider::~AwayLinkProvider()
{
    onStop();
    s_instance = nullptr;
}

AwayLinkProvider *AwayLinkProvider::instance()
{
    return s_instance;
}

QString AwayLinkProvider::displayName() const
{
    return i18nc("@label a connection through the internet", "Away");
}

// --- Settings

QJsonObject AwayLinkProvider::settings() const
{
    QFile file(m_folder.filePath(u"config.json"_s));
    return file.open(QIODevice::ReadOnly) ? QJsonDocument::fromJson(file.readAll()).object() : QJsonObject();
}

QString AwayLinkProvider::host() const
{
    return settings().value(u"host"_s).toString();
}

QString AwayLinkProvider::device() const
{
    const QString id = settings().value(u"device"_s).toString();
    return KdeConnectConfig::instance().trustedDevices().contains(id) ? id : QString();
}

QByteArray AwayLinkProvider::key() const
{
    const QString id = device();
    return id.isEmpty() ? QByteArray() : QByteArray::fromBase64(KdeConnectConfig::instance().getDeviceProperty(id, KEY_PROPERTY).toLatin1());
}

QByteArray AwayLinkProvider::phoneCertificate() const
{
    QFile file(m_folder.filePath(u"phone.pem"_s));
    return file.open(QIODevice::ReadOnly) ? file.readAll() : QByteArray();
}

bool AwayLinkProvider::configured() const
{
    return !key().isEmpty() && m_folder.exists(u"laptop.pem"_s) && m_folder.exists(u"phone.pem"_s);
}

bool AwayLinkProvider::enabled() const
{
    return configured() && KdeConnectConfig::instance().getDeviceProperty(device(), ENABLED_PROPERTY) == "true"_L1;
}

bool AwayLinkProvider::knows(const QString &deviceId, const QByteArray &offered) const
{
    const QByteArray known = key();
    return !known.isEmpty() && device() == deviceId && known == offered;
}

bool AwayLinkProvider::knows(const QString &deviceId) const
{
    return !key().isEmpty() && device() == deviceId;
}

bool AwayLinkProvider::accept(const QString &deviceId, const QByteArray &key, const QByteArray &request)
{
    auto &config = KdeConnectConfig::instance();
    const QString host = this->host();
    if (host.isEmpty() || !PhoneAuth::isKey(key) || !config.trustedDevices().contains(deviceId)) {
        return false;
    }
    const auto write = [this](const QString &name, const QByteArray &content) {
        QSaveFile file(m_folder.filePath(name));
        return file.open(QIODevice::WriteOnly) && file.setPermissions(QFile::ReadOwner | QFile::WriteOwner) && file.write(content) == content.size()
            && file.commit();
    };
    if (const QString before = device(); !before.isEmpty() && before != deviceId) {
        config.setDeviceProperty(before, KEY_PROPERTY, QString());
    }
    if (!write(u"pairing.pem"_s, config.getTrustedDeviceCertificate(deviceId).toPem()) || !write(u"own-id"_s, config.deviceId().toUtf8())
        || !write(u"phone.csr"_s, request) || !write(u"config.json"_s, QJsonDocument(QJsonObject{{u"host"_s, host}, {u"device"_s, deviceId}}).toJson())) {
        return false;
    }
    config.setDeviceProperty(deviceId, KEY_PROPERTY, QString::fromLatin1(key.toBase64()));
    endSession(); // it was opened with the key before
    if (m_server.isListening()) {
        unit(u"RestartUnit"_s); // it reads its files at the start
    }
    Q_EMIT changed();
    return true;
}

void AwayLinkProvider::forget()
{
    setEnabled(false);
    if (const QString id = device(); !id.isEmpty()) {
        KdeConnectConfig::instance().setDeviceProperty(id, KEY_PROPERTY, QString());
    }
    Q_EMIT changed();
}

// --- On and off

void AwayLinkProvider::onStart()
{
    QDBusConnection::sessionBus().registerObject(PATH, this, QDBusConnection::ExportScriptableContents);
    if (enabled()) {
        enable();
    }
    Q_EMIT changed();
}

void AwayLinkProvider::enable()
{
    if (m_server.isListening() || !enabled()) {
        return;
    }
    const QDir runtime(QStandardPaths::writableLocation(QStandardPaths::RuntimeLocation));
    const QString folder = runtime.filePath(u"remote-it-up"_s);
    runtime.mkpath(folder);
    QFile::setPermissions(folder, QFile::ReadOwner | QFile::WriteOwner | QFile::ExeOwner);
    const QString path = folder + u"/away.sock"_s;
    QLocalServer::removeServer(path);
    if (!m_server.listen(path)) {
        qCWarning(KDECONNECT_CORE) << "Away: cannot listen:" << m_server.errorString();
        return;
    }
    setState(u"connecting"_s);
    unit(u"StartUnit"_s);
    stayAwake();
}

void AwayLinkProvider::disable()
{
    if (!m_server.isListening()) {
        return;
    }
    bye(u"off"_s);
    endSession();
    m_server.close();
    if (m_control) {
        m_control->flush();
        m_control->disconnectFromServer();
    }
    // It ends by itself after the goodbye. This is for one that does not listen.
    QTimer::singleShot(3s, this, [this] {
        if (!m_server.isListening()) {
            unit(u"StopUnit"_s);
        }
    });
    setState(u"off"_s);
    stayAwake();
}

void AwayLinkProvider::onStop()
{
    if (m_server.isListening()) {
        finish(false);
        m_server.close();
    }
}

void AwayLinkProvider::setEnabled(bool enabled)
{
    const QString id = device();
    if (id.isEmpty() || (enabled && !configured())) {
        return;
    }
    KdeConnectConfig::instance().setDeviceProperty(id, ENABLED_PROPERTY, enabled ? u"true"_s : QString());
    if (enabled) {
        enable();
    } else {
        disable();
    }
    Q_EMIT changed();
}

void AwayLinkProvider::unit(const QString &method)
{
    if (!m_test) {
        QDBusMessage call = QDBusMessage::createMethodCall(u"org.freedesktop.systemd1"_s,
                                                           u"/org/freedesktop/systemd1"_s,
                                                           u"org.freedesktop.systemd1.Manager"_s,
                                                           method);
        call << u"remote-it-up-away.service"_s << u"replace"_s;
        QDBusConnection::sessionBus().asyncCall(call);
    }
}

void AwayLinkProvider::onNetworkChange()
{
    order({{u"do"_s, u"retry"_s}});
}

// --- The carrier

void AwayLinkProvider::welcome(QLocalSocket *socket)
{
    socket->setParent(this);
    connect(socket, &QLocalSocket::disconnected, socket, &QObject::deleteLater);
    auto patience = new QTimer(socket);
    connect(patience, &QTimer::timeout, socket, &QLocalSocket::abort);
    patience->start(5s);
    const auto first = [this, socket, patience] {
        if (!socket->canReadLine()) {
            if (socket->bytesAvailable() > MAX_LINE) {
                socket->abort();
            }
            return;
        }
        const QJsonObject who = QJsonDocument::fromJson(socket->readLine(MAX_LINE)).object();
        socket->disconnect(this);
        delete patience;
        if (const QString role = who.value(u"role"_s).toString(); role == "control"_L1) {
            control(socket);
        } else if (role == "link"_L1) {
            begin(socket, who.value(u"device"_s).toString());
        } else {
            socket->abort();
        }
    };
    connect(socket, &QLocalSocket::readyRead, this, first);
    first();
}

void AwayLinkProvider::control(QLocalSocket *socket)
{
    if (m_control) {
        m_control->abort();
    }
    m_control = socket;
    const auto read = [this, socket] {
        while (socket->canReadLine()) {
            heard(socket->readLine(MAX_LINE));
        }
        if (socket->bytesAvailable() > MAX_LINE) {
            socket->abort();
        }
    };
    connect(socket, &QLocalSocket::readyRead, this, read);
    connect(socket, &QLocalSocket::disconnected, this, [this, socket] {
        if (m_control == socket && m_server.isListening()) {
            setState(u"connecting"_s);
        }
        const auto waiting = std::exchange(m_waiting, {});
        for (const Waiting &one : waiting) {
            if (one.context) {
                one.then(0);
            }
        }
    });
    read();
}

void AwayLinkProvider::heard(const QByteArray &line)
{
    const QJsonObject said = QJsonDocument::fromJson(line).object();
    const QString what = said.value(u"ev"_s).toString();
    if (what == "state"_L1) {
        setState(said.value(u"state"_s).toString());
        checkUse(said.value(u"in"_s).toInteger() + said.value(u"out"_s).toInteger());
    } else if (what == "bye"_L1) {
        // The phone hung up by itself, so its next call needs a new fingerprint
        endSession();
    } else if (what == "port"_L1) {
        const Waiting one = m_waiting.take(said.value(u"id"_s).toInt());
        if (one.context) {
            one.then(quint16(said.value(u"local"_s).toInt()));
        }
    }
}

void AwayLinkProvider::order(const QJsonObject &what)
{
    if (m_control) {
        m_control->write(QJsonDocument(what).toJson(QJsonDocument::Compact) + '\n');
        m_control->flush();
    }
}

void AwayLinkProvider::offer(quint16 port, const QString &kind, int seconds)
{
    order({{u"do"_s, u"announce"_s}, {u"port"_s, port}, {u"kind"_s, kind}, {u"seconds"_s, seconds}});
}

void AwayLinkProvider::reach(quint16 port, const QString &kind, QObject *context, const std::function<void(quint16)> &then)
{
    if (!m_control || m_waiting.size() > 64) {
        then(0);
        return;
    }
    const int id = m_nextId++;
    m_waiting.insert(id, {context, then});
    order({{u"do"_s, u"connect"_s}, {u"id"_s, id}, {u"port"_s, port}, {u"kind"_s, kind}});
}

// --- The phone

void AwayLinkProvider::begin(QLocalSocket *socket, const QString &deviceId)
{
    const QByteArray key = this->key();
    if (deviceId.isEmpty() || deviceId != device() || key.isEmpty()) {
        socket->abort(); // unpaired meanwhile
        return;
    }
    finish(true); // a newer connection replaces the one before
    const DeviceInfo phone = KdeConnectConfig::instance().getTrustedDevice(deviceId);
    m_door = new AwayDoor(socket, phone, key, m_session, this);
    connect(m_door, &AwayDoor::opened, this, &AwayLinkProvider::opened);
    connect(m_door, &AwayDoor::startsAnew, this, &AwayLinkProvider::closeSession);
    connect(m_door, &AwayDoor::failed, this, [this] {
        finish(m_session);
    });
    NetworkPacket np = m_laptop->packet();
    m_door->tell(np);
}

void AwayLinkProvider::opened(const DeviceInfo &phone)
{
    AwayDoor *door = m_door;
    m_door.clear();
    m_link = new AwayDeviceLink(phone, this, door->takeSocket());
    door->deleteLater();
    m_return.stop();
    if (!m_session) {
        m_session = true;
        m_sessionEnd.start(SESSION);
        m_lockAfter = false;
        m_wasLocked = m_laptop->locked();
    }
    m_unused.setRemainingTime(UNUSED);
    qCInfo(KDECONNECT_CORE) << "Away: the phone is in";
    Q_EMIT connectionReceived(m_link);
    if (Device *device = Daemon::instance()->getDevice(phone.id)) {
        connect(device, &Device::linksChanged, this, &AwayLinkProvider::checkNear, Qt::UniqueConnection);
        connect(device, &Device::pairStateChanged, this, &AwayLinkProvider::checkNear, Qt::UniqueConnection);
    }
    checkNear();
    Q_EMIT changed();
}

void AwayLinkProvider::checkNear()
{
    const Device *device = m_link ? Daemon::instance()->getDevice(m_link->deviceId()) : nullptr;
    if (!device) {
        return;
    }
    const bool paired = device->isPaired();
    if (!paired || !device->getLocalIpAddress().isNull()) {
        // Not from inside of the change that told us
        QTimer::singleShot(0, this, [this, paired] {
            m_lockAfter = m_lockAfter && !paired;
            bye(paired ? u"near"_s : u"off"_s);
            endSession();
        });
    }
}

void AwayLinkProvider::bye(const QString &why)
{
    order({{u"do"_s, u"bye"_s}, {u"why"_s, why}});
}

void AwayLinkProvider::hangUp()
{
    bye(u"hung-up"_s);
    endSession();
}

/** Ends the connection. With @p mayReturn the fingerprint counts for a short while longer. */
void AwayLinkProvider::finish(bool mayReturn)
{
    if (m_door) {
        m_door->disconnect(this);
        m_door->deleteLater();
        m_door.clear();
    }
    if (m_link) {
        delete m_link; // onLinkDestroyed
    }
    if (!mayReturn) {
        endSession();
    }
}

void AwayLinkProvider::onLinkDestroyed(const QString &, DeviceLink *)
{
    m_link.clear();
    if (m_session) {
        m_return.start(RETURN);
    }
    QMetaObject::invokeMethod(this, &AwayLinkProvider::changed, Qt::QueuedConnection);
}

void AwayLinkProvider::endSession()
{
    closeSession();
    if (m_link || m_door) {
        finish(true); // not again into here: the session is over already
    }
    Q_EMIT changed();
}

/** What the fingerprint allowed is over. */
void AwayLinkProvider::closeSession()
{
    m_sessionEnd.stop();
    m_return.stop();
    const bool lock = std::exchange(m_session, false) && std::exchange(m_lockAfter, false);
    if (lock && !m_laptop->locked()) {
        qCInfo(KDECONNECT_CORE) << "Away: locking, as this connection had unlocked";
        m_laptop->lock();
    }
}

void AwayLinkProvider::checkUse(qint64 bytes)
{
    if (!m_link) {
        m_lastBytes = bytes;
        return;
    }
    if (bytes < m_lastBytes || bytes - m_lastBytes > USE_BYTES) {
        m_unused.setRemainingTime(UNUSED);
    } else if (m_unused.hasExpired()) {
        bye(u"unused"_s);
        endSession();
    }
    m_lastBytes = bytes;
}

// --- This laptop

void AwayLinkProvider::setState(const QString &state)
{
    if (state != m_state) {
        m_state = state;
        m_since = QDateTime::currentMSecsSinceEpoch();
        Q_EMIT changed();
    }
}

QString AwayLinkProvider::state() const
{
    return m_state;
}

QString AwayLinkProvider::deviceName() const
{
    const QString id = device();
    return id.isEmpty() ? QString() : KdeConnectConfig::instance().getTrustedDevice(id).name;
}

bool AwayLinkProvider::open() const
{
    return m_link;
}

qlonglong AwayLinkProvider::since() const
{
    return m_since;
}

/** A sleeping laptop cannot be reached, and nobody is there to wake it. An empty battery is worse. */
void AwayLinkProvider::stayAwake()
{
    const bool wanted = m_server.isListening() && (m_laptop->charging() || m_laptop->battery() > LOW_BATTERY);
    if (m_test || wanted == (m_awake != 0) || m_awakeAsked) {
        return;
    }
    QDBusMessage call = QDBusMessage::createMethodCall(u"org.gnome.SessionManager"_s,
                                                       u"/org/gnome/SessionManager"_s,
                                                       u"org.gnome.SessionManager"_s,
                                                       wanted ? u"Inhibit"_s : u"Uninhibit"_s);
    if (!wanted) {
        call << std::exchange(m_awake, 0);
        QDBusConnection::sessionBus().asyncCall(call);
        return;
    }
    constexpr uint suspend = 4;
    call << u"remote-it-up"_s << 0u << i18n("Away is on") << suspend;
    m_awakeAsked = true;
    auto watcher = new QDBusPendingCallWatcher(QDBusConnection::sessionBus().asyncCall(call), this);
    connect(watcher, &QDBusPendingCallWatcher::finished, this, [this, watcher] {
        watcher->deleteLater();
        m_awakeAsked = false;
        const QDBusPendingReply<uint> reply = *watcher;
        m_awake = reply.isError() ? 0 : reply.value();
        if (reply.isError()) {
            qCWarning(KDECONNECT_CORE) << "Away: cannot keep the laptop awake:" << reply.error().message();
        } else {
            stayAwake(); // it may have been switched off meanwhile
        }
    });
}

#include "moc_awaylinkprovider.cpp"
