/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "awaydevicelink.h"

#include <QNetworkProxy>
#include <QSslSocket>

#include "awaylinkprovider.h"
#include "awayrules.h"
#include "backends/lan/compositeuploadjob.h"
#include "backends/lan/lanlinkprovider.h"
#include "backends/lan/uploadjob.h"
#include "core_debug.h"
#include "daemon.h"
#include "device.h"

using namespace Qt::StringLiterals;

static constexpr int MAX_PACKET_SIZE = 8 * 1024 * 1024;
static constexpr int OFFER_SECONDS = 60;

AwayDeviceLink::AwayDeviceLink(const DeviceInfo &deviceInfo, AwayLinkProvider *parent, QLocalSocket *socket)
    : DeviceLink(deviceInfo.id, parent)
    , m_provider(parent)
    , m_socket(socket)
    , m_deviceInfo(deviceInfo)
{
    socket->setParent(this);
    connect(socket, &QLocalSocket::disconnected, this, &QObject::deleteLater);
    connect(socket, &QLocalSocket::readyRead, this, &AwayDeviceLink::read);
    QMetaObject::invokeMethod(this, &AwayDeviceLink::read, Qt::QueuedConnection);
}

bool AwayDeviceLink::sendPacket(NetworkPacket &np)
{
    if (!AwayRules::mayLeave(np)) {
        qCDebug(KDECONNECT_CORE) << "Away: kept" << np.type();
        return false; // another link may still take it
    }
    if (np.payload() && np.hasPayload()) {
        Device *device = Daemon::instance()->getDevice(deviceId());
        if (!device) {
            return false;
        }
        // Opens a port with TLS and sends the packet again with its number
        auto job = new CompositeUploadJob(device, false);
        job->addSubjob(new UploadJob(np));
        job->start();
        return true;
    }
    // The only two places that let the phone reach a port of this laptop, each once
    if (np.hasPayloadTransferInfo()) {
        m_provider->offer(np.payloadTransferInfo().value(u"port"_s).toInt(), u"bulk"_s, OFFER_SECONDS);
    } else if (np.type() == "kdeconnect.remoteitup.screen"_L1 && np.get<QString>(u"state"_s) == "open"_L1) {
        m_provider->offer(np.get<int>(u"port"_s), u"live"_s, OFFER_SECONDS);
    }
    return m_socket->write(np.serialize()) != -1;
}

void AwayDeviceLink::read()
{
    while (m_socket->canReadLine()) {
        NetworkPacket np;
        if (!NetworkPacket::unserialize(m_socket->readLine(), &np)) {
            continue;
        }
        // The rules look at whether there is a payload, and this is the only way one gets here
        const int port = np.hasPayloadTransferInfo() ? np.payloadTransferInfo().value(u"port"_s).toInt() : 0;
        if (port != 0) {
            np.setPayload(QSharedPointer<QSslSocket>::create(), np.payloadSize());
        }
        if (!AwayRules::mayArrive(np)) {
            qCDebug(KDECONNECT_CORE) << "Away: refused" << np.type();
            continue;
        }
        auto arrived = std::make_shared<Arrived>(Arrived{np, port == 0});
        m_arrived.enqueue(arrived);
        if (port != 0) {
            m_provider->reach(port, u"bulk"_s, this, [this, arrived](quint16 local) {
                const auto socket = arrived->packet.payload().staticCast<QSslSocket>();
                socket->setProxy(QNetworkProxy::NoProxy);
                LanLinkProvider::configureSslSocket(socket.data(), deviceId(), true);
                connect(socket.data(), &QAbstractSocket::disconnected, socket.data(), &QAbstractSocket::readChannelFinished);
                // Port 0 fails at once, and the receiver sees a broken transfer
                socket->connectToHostEncrypted(u"127.0.0.1"_s, local, QIODevice::ReadWrite);
                arrived->ready = true;
                deliver();
            });
        }
    }
    if (m_socket->bytesAvailable() > MAX_PACKET_SIZE) {
        qCWarning(KDECONNECT_CORE) << "Away: a packet that is too large";
        m_socket->abort();
        return;
    }
    deliver();
}

void AwayDeviceLink::deliver()
{
    while (!m_arrived.isEmpty() && m_arrived.head()->ready) {
        Q_EMIT receivedPacket(m_arrived.dequeue()->packet);
    }
}

#include "moc_awaydevicelink.cpp"
