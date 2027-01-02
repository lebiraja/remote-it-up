/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR
 * LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QHash>
#include <QThreadPool>

#include <core/kdeconnectplugin.h>

class SafeFolder;

class LaptopFilesPlugin : public KdeConnectPlugin
{
    Q_OBJECT

public:
    LaptopFilesPlugin(QObject *parent, const QVariantList &args);
    ~LaptopFilesPlugin() override;
    void receivePacket(const NetworkPacket &np) override;

private:
    struct Root;
    struct Transfer;

    QList<Root> offeredRoots() const;
    void sendList(const SafeFolder &folder, const QString &path, QVariantMap reply);
    void startTransfer(const SafeFolder &folder, const QString &path, const NetworkPacket &request, QVariantMap reply);
    void stopTransfer(const QString &id);
    void finishTransfer(Transfer *transfer, QString reason = {});
    void sendError(QVariantMap reply, const QString &reason);

    QHash<QString, Transfer *> m_transfers;
    QThreadPool m_hashPool;
};
