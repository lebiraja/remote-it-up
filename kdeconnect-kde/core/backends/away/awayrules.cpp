/**
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

#include "awayrules.h"

#include <QSet>

using namespace Qt::StringLiterals;

bool AwayRules::mayArrive(const NetworkPacket &np)
{
    static const QSet<QString> always{
        u"kdeconnect.battery"_s,
        u"kdeconnect.battery.request"_s,
        u"kdeconnect.connectivity_report"_s,
        u"kdeconnect.ping"_s,
        u"kdeconnect.findmyphone.request"_s,
        u"kdeconnect.clipboard"_s,
        u"kdeconnect.share.request.update"_s,
        u"kdeconnect.mousepad.request"_s,
        u"kdeconnect.presenter"_s,
        u"kdeconnect.mpris.request"_s,
        u"kdeconnect.systemvolume.request"_s,
        u"kdeconnect.notification.request"_s,
        u"kdeconnect.remoteitup.files.request"_s,
        u"kdeconnect.remoteitup.screen.request"_s,
        // Sealed from root's helper to the phone's Keystore. The phone refuses sudo unless it is near.
        u"kdeconnect.remoteitup.approve"_s,
    };
    const QString type = np.type();
    if (always.contains(type)) {
        return true;
    }
    if (type == "kdeconnect.share.request"_L1) {
        // Files and text. Nothing may open by itself on a laptop that nobody sits at.
        return !np.has(u"url"_s) && !np.get<bool>(u"open"_s, false);
    }
    if (type == "kdeconnect.lock.request"_L1) {
        return true; // unlocking is not possible with it, see plugins/lockdevice
    }
    if (type == "kdeconnect.remoteitup.power.request"_L1) {
        return np.get<QString>(u"action"_s) == "lock"_L1; // the others need a fingerprint for each use, not built yet
    }
    if (type == "kdeconnect.remoteitup.notes"_L1) {
        return !np.hasPayload(); // texts only, recordings wait until near
    }
    return false;
}

bool AwayRules::mayLeave(const NetworkPacket &np)
{
    static const QSet<QString> always{
        u"kdeconnect.battery"_s,
        u"kdeconnect.battery.request"_s,
        u"kdeconnect.ping"_s,
        u"kdeconnect.findmyphone.request"_s,
        u"kdeconnect.lock"_s,
        u"kdeconnect.mousepad.echo"_s,
        u"kdeconnect.mousepad.keyboardstate"_s,
        u"kdeconnect.mpris"_s,
        u"kdeconnect.systemvolume"_s,
        u"kdeconnect.notification"_s,
        u"kdeconnect.remoteitup.away.laptop"_s,
        u"kdeconnect.remoteitup.power"_s,
        u"kdeconnect.remoteitup.screen"_s,
        u"kdeconnect.remoteitup.files"_s,
        u"kdeconnect.remoteitup.approve"_s,
    };
    if (np.type() == "kdeconnect.remoteitup.notes.request"_L1) {
        return np.get<QString>(u"want"_s) != "audio"_L1;
    }
    return always.contains(np.type());
}
