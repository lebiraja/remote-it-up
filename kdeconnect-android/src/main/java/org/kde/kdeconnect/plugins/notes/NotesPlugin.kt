/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.notes

import android.database.ContentObserver
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.PluginFactory.LoadablePlugin
import org.kde.kdeconnect_tp.R

/** Lets the laptop copy the notes of Edge Notes. Read only: the laptop decides what to ask for and when. */
@LoadablePlugin
class NotesPlugin : Plugin() {
    override val displayName: String
        get() = context.getString(R.string.notes_plugin)

    override val description: String
        get() = context.getString(R.string.notes_plugin_desc)

    private val reader by lazy { NotesReader(context.contentResolver) }
    private val scope = CoroutineScope(Dispatchers.IO)
    private val oneAtATime = Dispatchers.IO.limitedParallelism(1)

    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            changes.trySend(Unit)
        }
    }
    private var observing = false

    @Volatile
    private var sending: NetworkPacket? = null

    override fun onCreate() {
        observe()
        scope.launch {
            for (change in changes) {
                device.sendPacket(NetworkPacket(PACKET_TYPE_NOTES).also { it["kind"] = "changed" })
                delay(CHANGED_INTERVAL_MS)
            }
        }
    }

    @Synchronized
    override fun onDestroy() {
        scope.cancel()
        sending?.cancel()
        context.contentResolver.unregisterContentObserver(observer)
    }

    /** Android refuses this while Edge Notes is missing or denies access, so every list request tries again. */
    @Synchronized
    private fun observe() {
        if (observing || !scope.isActive) return
        try {
            context.contentResolver.registerContentObserver(NotesReader.NOTES_URI, true, observer)
            observing = true
        } catch (_: SecurityException) {
            Log.i("NotesPlugin", "Edge Notes cannot be watched")
        }
    }

    override fun onPacketReceived(np: NetworkPacket): Boolean {
        if (np.type != PACKET_TYPE_NOTES_REQUEST) return false
        val key = np.getString("key")
        when (np.getString("want")) {
            "list" -> {
                val held = np.getStringList("held", emptyList()).filter(KEY::matches)
                scope.launch(oneAtATime) {
                    observe()
                    device.sendPacket(reader.list(held))
                }
            }
            "note" -> if (KEY.matches(key)) scope.launch(oneAtATime) { device.sendPacket(reader.note(key)) }
            "audio" -> if (KEY.matches(key)) scope.launch(oneAtATime) { sendAudio(reader.audio(key)) }
        }
        return true
    }

    /** Returns when the laptop has all of it, or the link is gone. */
    private fun sendAudio(np: NetworkPacket) {
        sending = np
        try {
            // After [sending] is set: onDestroy() cancels either the scope before this, or the packet after it
            if (scope.isActive) device.sendPacketBlocking(np, sendCallback, true)
        } finally {
            sending = null
            np.payload?.close() // The link does this too, but not when there is no link left
        }
    }

    private val sendCallback = object : Device.SendPacketStatusCallback() {
        override fun onSuccess() {}

        override fun onFailure(e: Throwable) {
            Log.w("NotesPlugin", "Sending audio failed: ${e.javaClass.simpleName}")
        }
    }

    override val supportedPacketTypes: Array<String> = arrayOf(PACKET_TYPE_NOTES_REQUEST)
    override val outgoingPacketTypes: Array<String> = arrayOf(PACKET_TYPE_NOTES)

    companion object {
        const val PACKET_TYPE_NOTES = "kdeconnect.remoteitup.notes"
        const val PACKET_TYPE_NOTES_REQUEST = "kdeconnect.remoteitup.notes.request"

        private const val CHANGED_INTERVAL_MS = 3000L

        /** "<id>-<createdAt>" */
        private val KEY = Regex("[0-9]{1,19}-[0-9]{1,19}")
    }
}
