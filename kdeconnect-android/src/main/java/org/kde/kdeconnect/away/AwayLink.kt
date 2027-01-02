/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import android.content.Context
import android.net.Network
import android.util.Log
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.DeviceInfo
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.backends.BaseLink
import org.kde.kdeconnect.backends.BaseLinkProvider
import org.kde.kdeconnect.helpers.ThreadHelper
import org.kde.kdeconnect.helpers.security.SslHelper
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.cert.Certificate

/** Hands the laptop over to KDE Connect as one more way to reach it, once it is open. */
class AwayLinkProvider internal constructor(private val manager: AwayManager?) : BaseLinkProvider() {
    constructor(context: Context) : this(AwayManager.of(context))

    init {
        manager?.provider = this
    }

    override val name = NAME
    override val priority = 15 // after LAN, before Bluetooth

    override fun onStart() = Unit // only when Lebi asks for it
    override fun onStop() = manager?.hangUp() ?: Unit
    override fun onNetworkChange(network: Network?) = Unit // also means "look again", and leaves out mobile data: see AwayManager

    internal fun opened(link: AwayLink) = onConnectionReceived(link)

    companion object {
        const val NAME = "AwayLinkProvider"
    }
}

/**
 * One connection with the laptop through the relay. Until the laptop says `open`, only the messages of
 * Away itself pass. After that every packet passes [AwayRules], in both directions.
 */
internal class AwayLink(
    context: Context,
    provider: AwayLinkProvider,
    private val wire: Wire,
    private val own: NetworkPacket,
    private val laptopId: String,
    private val certificate: Certificate,
    private val onRefused: () -> Unit = {},
    private val onAway: (AwayLink, NetworkPacket) -> Unit,
) : BaseLink(context, provider) {
    /** The way to the laptop, already sealed. */
    interface Wire : java.io.Closeable {
        val input: InputStream
        val output: OutputStream

        /** A stream to a port of the laptop, for a file that it offers. */
        fun dial(port: Int): Socket

        /** The laptop may call this local port once. */
        fun announce(port: Int, ms: Long)
    }

    override val name = "AwayLink"
    override lateinit var deviceInfo: DeviceInfo
        private set

    @Volatile private var open = false

    /** Reads until the connection ends. */
    fun run() {
        try {
            write(own)
            val input = wire.input.buffered()
            val identity = NetworkPacket.unserialize(readLine(input) ?: return)
            if (!DeviceInfo.isValidIdentityPacket(identity) || identity.getString("deviceId") != laptopId) return
            deviceInfo = DeviceInfo.fromIdentityPacketAndCert(identity, certificate)
            while (true) {
                val line = readLine(input) ?: return
                val np = try {
                    NetworkPacket.unserialize(line)
                } catch (_: Exception) {
                    continue
                }
                receive(np)
            }
        } catch (e: IOException) {
            Log.i(TAG, "ended: ${e.message}")
        } catch (e: org.json.JSONException) {
            Log.w(TAG, "not a laptop", e)
        } finally {
            wire.close()
            if (open) linkProvider.onConnectionLost(this)
        }
    }

    private fun receive(np: NetworkPacket) {
        if (np.type == PACKET_TYPE_AWAY || np.type == PACKET_TYPE_LAPTOP) {
            if (np.type == PACKET_TYPE_AWAY && np.getString("state") == "open" && !open) {
                open = true
                (linkProvider as AwayLinkProvider).opened(this)
            }
            onAway(this, np)
            return
        }
        if (!open || !AwayRules.mayArrive(np)) {
            Log.i(TAG, "refused ${np.type}")
            return
        }
        if (np.hasPayloadTransferInfo()) {
            var socket: Socket? = null
            try {
                socket = wire.dial(np.payloadTransferInfo.getValue("port").jsonPrimitive.int)
                socket = SslHelper.convertToSslSocket(context, socket, deviceId, isDeviceTrusted = true, clientMode = true)
                np.payload = NetworkPacket.Payload(socket, np.payloadSize)
            } catch (e: Exception) {
                socket?.close()
                Log.w(TAG, "no payload", e)
            }
        }
        packetReceived(np)
    }

    /** For the messages of Away itself, also before it is open. */
    fun write(np: NetworkPacket) = synchronized(wire) { wire.output.write(np.serialize().toByteArray()) }

    override fun sendPacket(np: NetworkPacket, callback: Device.SendPacketStatusCallback, sendPayloadFromSameThread: Boolean): Boolean {
        // The payload stays as it is if refused: the next link may still take it
        if (!open || !AwayRules.mayLeave(np)) {
            if (open && AwayRules.wasPressed(np)) onRefused()
            return false
        }
        val door = if (np.hasPayload()) ServerSocket(0, 1, InetAddress.getLoopbackAddress()) else null
        try {
            if (door != null) {
                np.payloadTransferInfo = buildJsonObject { put("port", door.localPort) }
                wire.announce(door.localPort, OFFER_MS)
            }
            write(np)
        } catch (e: IOException) {
            door?.close()
            np.payload?.close()
            callback.onFailure(e)
            return false
        }
        if (door != null) {
            val send = {
                try {
                    sendPayload(np, callback, door)
                    if (!np.isCanceled) callback.onSuccess()
                } catch (e: Exception) {
                    callback.onFailure(e)
                }
            }
            if (sendPayloadFromSameThread) send() else ThreadHelper.runOnNewThread(send)
        } else {
            callback.onSuccess()
        }
        return true
    }

    private fun sendPayload(np: NetworkPacket, callback: Device.SendPacketStatusCallback, door: ServerSocket) {
        val payload = np.payload!!
        try {
            door.soTimeout = OFFER_MS.toInt()
            val plain = door.use { it.accept() }
            SslHelper.convertToSslSocket(context, plain, deviceId, isDeviceTrusted = true, clientMode = false).use { socket ->
                val from = payload.inputStream ?: throw IOException("no payload")
                val buffer = ByteArray(64 * 1024)
                var sent = 0L
                var shown = 0L
                while (!np.isCanceled) {
                    val n = from.read(buffer)
                    if (n < 0) break
                    socket.outputStream.write(buffer, 0, n)
                    sent += n
                    val now = System.nanoTime() / 1_000_000
                    if (np.payloadSize > 0 && now - shown > 500) {
                        shown = now
                        callback.onPayloadProgressChanged((100 * sent / np.payloadSize).toInt())
                    }
                }
                socket.outputStream.flush()
            }
        } finally {
            door.close()
            payload.close()
        }
    }

    /** Somebody wants the device gone, for example as it was unpaired. */
    override fun disconnect() = wire.close()

    companion object {
        private const val TAG = "KDE/Away"
        private const val OFFER_MS = 30_000L
        private const val MAX_LINE = 8 * 1024 * 1024

        const val PACKET_TYPE_AWAY = "kdeconnect.remoteitup.away"
        const val PACKET_TYPE_AWAY_REQUEST = "kdeconnect.remoteitup.away.request"
        const val PACKET_TYPE_LAPTOP = "kdeconnect.remoteitup.away.laptop"

        internal fun readLine(from: InputStream): String? {
            val line = java.io.ByteArrayOutputStream()
            while (true) {
                val b = from.read()
                if (b < 0) return null
                if (b == '\n'.code) return line.toString("UTF-8")
                if (line.size() >= MAX_LINE) throw IOException("line too long")
                line.write(b)
            }
        }
    }
}
