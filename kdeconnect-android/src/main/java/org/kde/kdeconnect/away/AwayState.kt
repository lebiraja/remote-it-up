/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.StateFlow

/** Everything the Away page shows. See docs/away/protocol.md. */
data class AwayState(
    val laptopName: String,
    val setup: Setup = Setup.NONE,
    val place: Place = Place.NOWHERE,
    val line: Line = Line.IDLE,
    /** Why the last try failed. Stays until the next one. */
    val problem: Problem? = null,
    /** The fingerprint was given for this connection, so the features work. */
    val open: Boolean = false,
    /** There and back, in ms. Null if not connected through the relay. */
    val delayMs: Int? = null,
    /** Sent and received since this connection began. */
    val bytes: Long = 0,
    /** What the laptop last said about itself, and when (ms since 1970). */
    val laptop: Laptop? = null,
    val lastSeen: Long? = null,
    /** What it said before it went, such as `sleep`. */
    val goodbye: String? = null,
    /** Result of "Ready to leave", null while it was not asked for. */
    val checks: List<Check>? = null,
) {
    enum class Setup {
        /** Nothing done yet. Possible only near the laptop. */
        NONE,

        /** This phone's request is on the laptop. Lebi has to sign it at Cloudflare. */
        WAITING_FOR_CERTIFICATE,
        READY,
    }

    enum class Place { DESK, SAME_NETWORK, AWAY, NOWHERE }

    enum class Line { IDLE, CONNECTING, WAITING_FOR_LAPTOP, CONNECTED }

    enum class Problem {
        NO_INTERNET, NOT_ALLOWED, DAILY_LIMIT, RELAY_SILENT, LAPTOP_SILENT, WRONG_DEVICE, FINGERPRINT_FAILED, KEY_LOST,
    }

    data class Laptop(val battery: Int?, val charging: Boolean, val locked: Boolean, val lidClosed: Boolean)

    /** One line of "Ready to leave". [ok] is null while it is being checked. */
    data class Check(val id: Id, val ok: Boolean?) {
        enum class Id { AWAY_ON, SEATED, CHARGING, LID_OPEN, NOT_ON_HOTSPOT, NO_RESTART_WAITING, SCREEN_ALLOWED }
    }
}

interface AwayActions {
    val state: StateFlow<AwayState>

    /** Starts the setup with the laptop, which has to be near. */
    fun setUp(activity: FragmentActivity)

    /** Calls the laptop, then asks for the fingerprint. */
    fun connect(activity: FragmentActivity)

    /** Asks for the fingerprint again, for example after it was refused. */
    fun open(activity: FragmentActivity)
    fun hangUp()
    fun check()
}
