/**
 * SPDX-FileCopyrightText: 2016 Saikrishna Arcot <saiarcot895@gmail.com>
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QBluetoothAddress>
#include <QBluetoothLocalDevice>
#include <QBluetoothServer>
#include <QSet>
#include <QBluetoothSocket>
#include <QBluetoothUuid>
#include <QObject>
#include <QPointer>

#include "../devicelink.h"

class BluetoothDeviceLink;
class ConnectionMultiplexer;
class MultiplexChannel;
class BluetoothLinkProvider;

class BluetoothLinkProviderImpl : public QObject
{
    Q_OBJECT

public:
    BluetoothLinkProviderImpl(bool disabled = false, BluetoothLinkProvider *parent = nullptr);

    ~BluetoothLinkProviderImpl() override;

    void enable();
    void disable();
    bool hasLinks() const
    {
        return !mLinks.isEmpty();
    }

public Q_SLOTS:
    virtual void onNetworkChange();
    virtual void onStart();
    virtual void onStop();
    virtual void onLinkDestroyed(const QString &deviceId, DeviceLink *oldPtr);
    /** Calls paired phones directly, without scanning */
    void dialPairedPhones();
    void connectError();

private Q_SLOTS:
    void socketDisconnected(const QBluetoothAddress &peerAddress, MultiplexChannel *socket);

    void serverNewConnection();
    void serverDataReceived(const QBluetoothAddress &peerAddress, QSharedPointer<MultiplexChannel> socket);
    void clientConnected(QPointer<QBluetoothSocket> socket);
    void clientIdentityReceived(const QBluetoothAddress &peerAddress, QSharedPointer<MultiplexChannel> socket);

Q_SIGNALS:
    void connectionReceived(DeviceLink *);
    void trustedPhoneConnected(const QBluetoothAddress &address);

private:
    void addLink(BluetoothDeviceLink *deviceLink, const QString &deviceId, const QBluetoothAddress &peer);
    bool isCertificateValid(const DeviceInfo &deviceInfo);
    void tryToInitialise();
    void handleIncomingSocket(QBluetoothSocket *socket);
    void dial(const QBluetoothAddress &address);

    QBluetoothUuid mServiceUuid;
    QPointer<QBluetoothServer> mBluetoothServer;
    QBluetoothServiceInfo mKdeconnectService;
    bool mDisabled;

    QMap<QString, DeviceLink *> mLinks;

    QMap<QBluetoothAddress, ConnectionMultiplexer *> mSockets;
    QSet<QBluetoothAddress> mDialing;
    BluetoothLinkProvider *mParent;
};
