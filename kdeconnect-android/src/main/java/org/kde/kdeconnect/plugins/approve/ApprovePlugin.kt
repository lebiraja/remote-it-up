/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import android.content.Intent
import android.util.Base64
import org.kde.kdeconnect.BackgroundService
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.PluginFactory.LoadablePlugin
import org.kde.kdeconnect_tp.R

/**
 * Approves sudo and unlocks the laptop with this phone's fingerprint reader.
 *
 * Packets only carry the bytes of a stream that is encrypted and signed end to end with the
 * laptop's root helper, so being paired in KDE Connect is not enough to ask or to approve.
 */
@LoadablePlugin
class ApprovePlugin : Plugin() {
    private class Session(val wire: RelayedWire) {
        var received = 0
    }

    private val sessions = HashMap<String, Session>()

    /** Copies of a packet can arrive after their session is over. They must not open it again. */
    private val seen = ArrayDeque<String>()

    override val displayName: String
        get() = context.getString(R.string.approve_plugin)

    override val description: String
        get() = context.getString(R.string.approve_plugin_desc)

    override fun onPacketReceived(np: NetworkPacket): Boolean {
        if (np.type != PACKET_TYPE_APPROVE) return false
        val id = np.getString("session")
        val number = np.getInt("number", -1)
        synchronized(sessions) {
            val session = sessions[id] ?: open(id, number) ?: return true
            if (number != session.received) return true // a copy from another link
            session.received++
            session.wire.feed(Base64.decode(np.getString("data", ""), Base64.DEFAULT))
            if (np.getBoolean("close", false)) {
                sessions.remove(id)
                session.wire.end()
            }
        }
        return true
    }

    private fun open(id: String, number: Int): Session? {
        val approver = BackgroundService.instance?.approver
        if (number != 0 || id in seen || approver == null || sessions.size >= MAX_SESSIONS) return null
        seen.addLast(id)
        if (seen.size > MAX_SEEN) seen.removeFirst()
        var sent = 0
        val wire = RelayedWire(near = { Proximity.ofDevice(context, device) }) { data ->
            if (data == null) synchronized(sessions) { sessions.remove(id) }
            send(id, sent++, data)
        }
        approver.handle(wire)
        return Session(wire).also { sessions[id] = it }
    }

    /** Every packet goes over all links and is numbered, so that only the first copy counts. */
    private fun send(id: String, number: Int, data: ByteArray?) {
        val np = NetworkPacket(PACKET_TYPE_APPROVE)
        np["session"] = id
        np["number"] = number
        np["data"] = Base64.encodeToString(data ?: ByteArray(0), Base64.NO_WRAP)
        np["close"] = data == null
        device.sendPacketOnAllLinks(np)
    }

    override fun onDestroy() {
        synchronized(sessions) {
            sessions.values.forEach { it.wire.end() }
            sessions.clear()
        }
    }

    override fun getUiButtons(): List<PluginUiButton> = listOf(
        PluginUiButton(context.getString(R.string.approve_plugin), R.drawable.riu_finger) { activity ->
            activity.startActivity(Intent(activity, ApproveSetupActivity::class.java))
        },
    )

    override val supportedPacketTypes: Array<String> = arrayOf(PACKET_TYPE_APPROVE)
    override val outgoingPacketTypes: Array<String> = arrayOf(PACKET_TYPE_APPROVE)

    internal companion object {
        const val PACKET_TYPE_APPROVE = "kdeconnect.remoteitup.approve"
        private const val MAX_SESSIONS = 8
        private const val MAX_SEEN = 64
    }
}
