/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import org.kde.kdeconnect.NetworkPacket

/**
 * What may pass between this phone and the laptop when they are on different networks. The same list as
 * docs/away/features.md, section 1, and awayrules.cpp on the laptop. What is not in it is refused.
 */
internal object AwayRules {
    private val OUT = setOf(
        "kdeconnect.battery",
        "kdeconnect.battery.request",
        "kdeconnect.connectivity_report",
        "kdeconnect.ping",
        "kdeconnect.findmyphone.request",
        "kdeconnect.clipboard",
        "kdeconnect.share.request.update",
        "kdeconnect.mousepad.request",
        "kdeconnect.presenter",
        "kdeconnect.mpris.request",
        "kdeconnect.systemvolume.request",
        "kdeconnect.notification.request",
        "kdeconnect.lock.request",
        "kdeconnect.remoteitup.files.request",
        "kdeconnect.remoteitup.screen.request",
        "kdeconnect.remoteitup.approve",
    )

    private val IN = setOf(
        "kdeconnect.battery",
        "kdeconnect.battery.request",
        "kdeconnect.ping",
        "kdeconnect.findmyphone.request",
        "kdeconnect.lock",
        "kdeconnect.mousepad.echo",
        "kdeconnect.mousepad.keyboardstate",
        "kdeconnect.mpris",
        "kdeconnect.systemvolume",
        "kdeconnect.notification",
        "kdeconnect.remoteitup.power",
        "kdeconnect.remoteitup.screen",
        "kdeconnect.remoteitup.files",
        // Sealed by root's helper on the laptop. sudo is refused by Proximity, as this link is not near.
        "kdeconnect.remoteitup.approve",
    )

    fun mayLeave(np: NetworkPacket): Boolean = when (np.type) {
        // Files and text. Nothing may open by itself on a laptop that nobody sits at.
        "kdeconnect.share.request" -> "url" !in np && !np.getBoolean("open", false)
        "kdeconnect.remoteitup.power.request" -> np.getString("action") == "lock"
        "kdeconnect.remoteitup.notes" -> !np.hasPayload()
        else -> np.type in OUT
    }

    /** Somebody pressed a button for it, so a refusal needs an answer. The others are sent by themselves. */
    fun wasPressed(np: NetworkPacket): Boolean = when (np.type) {
        "kdeconnect.runcommand.request" -> "key" in np
        "kdeconnect.remoteitup.power.request", "kdeconnect.share.request" -> true
        else -> false
    }

    fun mayArrive(np: NetworkPacket): Boolean = when (np.type) {
        "kdeconnect.remoteitup.notes.request" -> np.getString("want") != "audio"
        else -> np.type in IN
    }
}
