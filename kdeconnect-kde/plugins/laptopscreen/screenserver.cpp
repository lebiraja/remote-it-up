/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "screenserver.h"

#include <QCryptographicHash>
#include <QDir>
#include <QFile>
#include <QStandardPaths>
#include <QTcpSocket>

#include <core/sslhelper.h>

#include <arpa/inet.h>
#include <cerrno>
#include <csignal>
#include <fcntl.h>
#include <net/if.h>
#include <netinet/tcp.h>
#include <sched.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <unistd.h>

static constexpr quint16 PORT = 3389; // nobody else is in that network, so it is always free
static constexpr int SOCKETS = 32; // one for each connection of a session

/** Between fork and exec only plain system calls are allowed, so no Qt and no memory in here. */
static bool writeFile(const char *path, const char *text)
{
    const int fd = ::open(path, O_WRONLY | O_CLOEXEC);
    const auto length = static_cast<ssize_t>(strlen(text));
    const bool written = fd >= 0 && ::write(fd, text, length) == length;
    if (fd >= 0) {
        ::close(fd);
    }
    return written;
}

static const char *enterPrivateNetwork(int channel, const char *uidMap, const char *gidMap, pid_t parent)
{
    // If this helper dies, however that happens, the server goes with it
    if (::prctl(PR_SET_PDEATHSIG, SIGKILL) != 0 || ::getppid() != parent) {
        return "parent";
    }
    if (::unshare(CLONE_NEWUSER | CLONE_NEWNET) != 0) {
        return "private network";
    }
    // Same user as before, so that the desktop still talks to it
    if (!writeFile("/proc/self/setgroups", "deny") || !writeFile("/proc/self/uid_map", uidMap) || !writeFile("/proc/self/gid_map", gidMap)) {
        return "user of the private network";
    }
    const int any = ::socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    ifreq loopback{};
    loopback.ifr_name[0] = 'l';
    loopback.ifr_name[1] = 'o';
    loopback.ifr_flags = IFF_UP | IFF_RUNNING;
    if (any < 0 || ::ioctl(any, SIOCSIFFLAGS, &loopback) != 0) {
        return "loopback of the private network";
    }
    ::close(any);

    // A socket stays in the network it was made in. Whoever holds these can reach the server, nobody else can.
    int sockets[SOCKETS];
    for (int &fd : sockets) {
        fd = ::socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
        if (fd < 0) {
            return "sockets of the private network";
        }
    }
    char byte = 0;
    iovec data{&byte, 1};
    alignas(cmsghdr) char room[CMSG_SPACE(sizeof(sockets))]{};
    msghdr message{};
    message.msg_iov = &data;
    message.msg_iovlen = 1;
    message.msg_control = room;
    message.msg_controllen = sizeof(room);
    cmsghdr *header = CMSG_FIRSTHDR(&message);
    header->cmsg_level = SOL_SOCKET;
    header->cmsg_type = SCM_RIGHTS;
    header->cmsg_len = CMSG_LEN(sizeof(sockets));
    memcpy(CMSG_DATA(header), sockets, sizeof(sockets));
    return ::sendmsg(channel, &message, MSG_NOSIGNAL) == 1 ? nullptr : "handing over the sockets";
}

ScreenServer::ScreenServer(const QString &program, const QStringList &arguments, QObject *parent)
    : QObject(parent)
    , m_folder(QStandardPaths::writableLocation(QStandardPaths::RuntimeLocation) + QStringLiteral("/remote-it-up-screen-XXXXXX"))
{
    m_process.setProgram(program);
    m_process.setArguments(arguments);
    m_process.setStandardInputFile(QProcess::nullDevice());
    m_process.setStandardOutputFile(QProcess::nullDevice());
    m_process.setStandardErrorFile(QProcess::nullDevice()); // its messages name addresses
    m_look.setInterval(50);
    connect(&m_look, &QTimer::timeout, this, &ScreenServer::lookForPort);
    connect(&m_process, &QProcess::errorOccurred, this, [this](QProcess::ProcessError error) {
        if (error == QProcess::FailedToStart) {
            fail(m_process.errorString());
        }
    });
    connect(&m_process, &QProcess::finished, this, [this] {
        fail(QStringLiteral("it stopped"));
    });
}

ScreenServer::~ScreenServer()
{
    m_over = true;
    m_process.terminate();
    if (!m_process.waitForFinished(1000)) {
        m_process.kill();
        m_process.waitForFinished(1000);
    }
    for (const int fd : std::as_const(m_sockets)) {
        ::close(fd);
    }
}

bool ScreenServer::writeSettings()
{
    const QSslKey key = SslHelper::generateRsaPrivateKey();
    const QSslCertificate certificate = SslHelper::generateSelfSignedCertificate(key, QStringLiteral("Remote It Up"));
    m_fingerprint = certificate.digest(QCryptographicHash::Sha256).toHex();

    const auto write = [this](const QString &name, const QByteArray &text) {
        QFile file(m_folder.filePath(name));
        return file.open(QIODevice::WriteOnly | QIODevice::NewOnly, QFileDevice::ReadOwner | QFileDevice::WriteOwner) && file.write(text) == text.size();
    };
    return m_folder.isValid() && !certificate.isNull() && QDir(m_folder.path()).mkpath(QStringLiteral("glib-2.0/settings"))
        && write(QStringLiteral("certificate.pem"), certificate.toPem()) && write(QStringLiteral("key.pem"), key.toPem())
        && write(QStringLiteral("glib-2.0/settings/keyfile"),
                 QStringLiteral("[org/gnome/desktop/remote-desktop/rdp]\nenable=true\nview-only=false\nnegotiate-port=false\nport=%1\n"
                                "tls-cert='%2/certificate.pem'\ntls-key='%2/key.pem'\n")
                     .arg(PORT)
                     .arg(m_folder.path())
                     .toUtf8());
}

void ScreenServer::chooseGraphics(QProcessEnvironment &environment, const QString &sys, const QString &usr)
{
    const QDir cards(sys + QStringLiteral("/class/drm"));
    QByteArray vendor;
    const auto names = cards.entryList({QStringLiteral("card?")}, QDir::Dirs);
    for (const QString &name : names) {
        const auto read = [&](const char *what) {
            QFile file(cards.filePath(name + QStringLiteral("/device/") + QLatin1String(what)));
            return file.open(QIODevice::ReadOnly) ? file.readAll().trimmed() : QByteArray();
        };
        if (read("boot_vga") == "1") {
            vendor = read("vendor");
        }
    }
    const bool intel = vendor == "0x8086";
    if (!intel && vendor != "0x1002") {
        return;
    }
    environment.insert(QStringLiteral("CUDA_VISIBLE_DEVICES"), QString());
    if (const QString mesa = usr + QStringLiteral("/share/glvnd/egl_vendor.d/50_mesa.json"); QFile::exists(mesa)) {
        environment.insert(QStringLiteral("__EGL_VENDOR_LIBRARY_FILENAMES"), mesa);
    }
    const QDir vulkan(usr + QStringLiteral("/share/vulkan/icd.d"));
    const auto drivers = vulkan.entryList({intel ? QStringLiteral("intel_icd*.json") : QStringLiteral("radeon_icd*.json")}, QDir::Files);
    if (!drivers.isEmpty()) {
        environment.insert(QStringLiteral("VK_DRIVER_FILES"), vulkan.filePath(drivers.first()));
    }
    if (intel && QFile::exists(usr + QStringLiteral("/lib/dri/iHD_drv_video.so"))) {
        environment.insert(QStringLiteral("LIBVA_DRIVER_NAME"), QStringLiteral("iHD"));
    }
}

void ScreenServer::start(const QString &user, const QString &password)
{
    int channel[2];
    if (!writeSettings() || ::socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, channel) != 0) {
        fail(QStringLiteral("could not prepare it"));
        return;
    }
    QProcessEnvironment environment = QProcessEnvironment::systemEnvironment();
    environment.insert(QStringLiteral("GSETTINGS_BACKEND"), QStringLiteral("keyfile"));
    environment.insert(QStringLiteral("XDG_CONFIG_HOME"), m_folder.path());
    environment.insert(QStringLiteral("XDG_DATA_HOME"), m_folder.path());
    environment.insert(QStringLiteral("GNOME_REMOTE_DESKTOP_TEST_RDP_USERNAME"), user);
    environment.insert(QStringLiteral("GNOME_REMOTE_DESKTOP_TEST_RDP_PASSWORD"), password);
    chooseGraphics(environment);
    m_process.setProcessEnvironment(environment);

    const QByteArray uidMap = QByteArray::number(::getuid()) + ' ' + QByteArray::number(::getuid()) + " 1";
    const QByteArray gidMap = QByteArray::number(::getgid()) + ' ' + QByteArray::number(::getgid()) + " 1";
    m_process.setChildProcessModifier([this, to = channel[1], uid = uidMap.constData(), gid = gidMap.constData(), parent = ::getpid()] {
        if (const char *problem = enterPrivateNetwork(to, uid, gid, parent)) {
            m_process.failChildProcessModifier(problem, errno);
        }
    });
    m_since.start();
    m_process.start();
    const bool started = m_process.waitForStarted(READY_MS);
    ::close(channel[1]);
    if (started) {
        takeSockets(channel[0]);
    }
    ::close(channel[0]);
    if (!started || m_sockets.isEmpty()) {
        fail(QStringLiteral("no private network"));
        return;
    }
    m_look.start();
}

void ScreenServer::takeSockets(int channel)
{
    char byte;
    iovec data{&byte, 1};
    alignas(cmsghdr) char room[CMSG_SPACE(SOCKETS * sizeof(int))]{};
    msghdr message{};
    message.msg_iov = &data;
    message.msg_iovlen = 1;
    message.msg_control = room;
    message.msg_controllen = sizeof(room);
    if (::recvmsg(channel, &message, MSG_CMSG_CLOEXEC) != 1) {
        return;
    }
    const cmsghdr *header = CMSG_FIRSTHDR(&message);
    if (header && header->cmsg_type == SCM_RIGHTS && header->cmsg_len == CMSG_LEN(SOCKETS * sizeof(int))) {
        m_sockets.resize(SOCKETS);
        memcpy(m_sockets.data(), CMSG_DATA(header), SOCKETS * sizeof(int));
    }
}

/** Trying to connect would count as a client, so read the kernel's list of listening ports instead. */
void ScreenServer::lookForPort()
{
    const QByteArray wanted = ':' + QByteArray::number(PORT, 16).toUpper().rightJustified(4, '0');
    for (const char *table : {"tcp", "tcp6"}) {
        QFile file(QStringLiteral("/proc/%1/net/%2").arg(m_process.processId()).arg(QLatin1String(table)));
        if (!file.open(QIODevice::ReadOnly)) {
            continue;
        }
        const auto lines = file.readAll().split('\n');
        for (const QByteArray &line : lines) {
            const auto fields = line.simplified().split(' ');
            if (fields.size() > 3 && fields[1].endsWith(wanted) && fields[3] == "0A") {
                m_look.stop();
                m_ready = true;
                Q_EMIT ready();
                return;
            }
        }
    }
    if (m_since.hasExpired(READY_MS)) {
        fail(QStringLiteral("it did not get ready"));
    }
}

void ScreenServer::fail(const QString &why)
{
    m_look.stop();
    if (std::exchange(m_over, true)) {
        return;
    }
    if (m_ready) {
        Q_EMIT ended();
    } else {
        Q_EMIT failed(why);
    }
}

QTcpSocket *ScreenServer::connectToServer(QObject *parent)
{
    if (!m_ready || m_over || m_sockets.isEmpty()) {
        return nullptr;
    }
    const int fd = m_sockets.takeFirst();
    const timeval limit{1, 0};
    const int on = 1;
    ::setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &limit, sizeof(limit)); // also limits connect()
    ::setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &on, sizeof(on));
    sockaddr_in address{};
    address.sin_family = AF_INET;
    address.sin_port = htons(PORT);
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    auto socket = new QTcpSocket(parent);
    if (::connect(fd, reinterpret_cast<sockaddr *>(&address), sizeof(address)) != 0 || !socket->setSocketDescriptor(fd)) {
        ::close(fd);
        delete socket;
        return nullptr;
    }
    return socket;
}

#include "moc_screenserver.cpp"
