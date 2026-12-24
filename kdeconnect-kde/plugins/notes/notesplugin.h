/**
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#pragma once

#include <QPointer>
#include <QSet>
#include <QTimer>

#include <core/kdeconnectplugin.h>

#include "notesstore.h"

class FileTransferJob;

#define PACKET_TYPE_NOTES QStringLiteral("kdeconnect.remoteitup.notes")
#define PACKET_TYPE_NOTES_REQUEST QStringLiteral("kdeconnect.remoteitup.notes.request")

/**
 * Copies the notes of the Edge Notes app to this laptop. Asks once after connecting and when the
 * phone says that something changed, for one thing at a time. Recordings are copied over Wi-Fi only.
 */
class NotesPlugin : public KdeConnectPlugin
{
    Q_OBJECT

public:
    explicit NotesPlugin(QObject *parent, const QVariantList &args);
    ~NotesPlugin() override;

    void receivePacket(const NetworkPacket &np) override;
    void connected() override;

private:
    struct Request {
        QString want;
        QString key;
    };

    void askForList();
    void next();
    void send(const Request &request);
    void receiveList(const NetworkPacket &np);
    void receiveAudio(const NetworkPacket &np);
    bool onWifi() const;
    bool hasRoomFor(qint64 bytes) const;

    NotesStore m_store;
    QList<Request> m_queue;
    /** What the phone is answering now. Empty want: nothing. */
    Request m_current;
    QMap<QString, qint64> m_audioBytes;
    /** Asked for since connecting. Nothing is asked for twice, or an odd file could be copied for ever. */
    QSet<QString> m_asked;
    bool m_listAgain = false;
    bool m_failed = false;
    QPointer<FileTransferJob> m_job;
    /** Until the next list */
    QTimer m_soon;
    /** For a phone that does not answer */
    QTimer m_patience;
};
