/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import org.kde.kdeconnect.helpers.security.RsaHelper
import org.kde.kdeconnect.helpers.security.SslHelper
import java.io.IOException
import java.net.InetSocketAddress
import java.security.cert.Certificate
import kotlin.concurrent.thread

/** A connection to the laptop's screen: the gate, and FreeRDP behind it. */
class RdpConnection(
    private val context: Context,
    private val door: ScreenSession.Door,
    private val address: InetSocketAddress,
    private val laptop: Certificate,
    private val events: ScreenSession.Events,
) : ScreenSession.Connection {
    /** The size of the laptop's screen, on the main thread */
    var onSize: (width: Int, height: Int) -> Unit = { _, _ -> }
        set(value) {
            field = value
            if (width > 0) value(width, height)
        }

    /** On the main thread, see [Rdp.Listener.onLine] */
    var onLine: (bytes: Int, slow: Boolean) -> Unit = { _, _ -> }

    /** Fewer pictures for less data */
    var saving = false
        set(value) {
            synchronized(this) { field = value }
            send(Rdp.KIND_SAVE, if (value) 1 else 0)
        }
    private var width = 0
    private var height = 0

    private val main = Handler(Looper.getMainLooper())
    private val gate = GateClient(RsaHelper.getPrivateKey(context), SslHelper.certificate, laptop)
    private var handle = 0L
    private var surface: Surface? = null
    private var watched = true
    private var closed = false

    private val listener = object : Rdp.Listener {
        override fun onSize(width: Int, height: Int) {
            main.post {
                this@RdpConnection.width = width
                this@RdpConnection.height = height
                this@RdpConnection.onSize(width, height)
            }
        }

        override fun onPicture(width: Int, height: Int) {
            main.post { events.onPicture() }
        }

        override fun onLine(bytes: Int, slow: Int) {
            main.post { this@RdpConnection.onLine(bytes, slow != 0) }
        }

        override fun onEnd(reason: Int, unused: Int) = ended(
            when (reason) {
                Rdp.END_CERTIFICATE -> Ending.WRONG_LAPTOP
                Rdp.END_LOGIN -> Ending.SERVER_FAILED
                else -> Ending.LOST
            },
        )
    }

    private fun ended(why: Ending) {
        main.post { events.onEnd(why) }
    }

    fun start() {
        thread(name = "screen-connect") {
            try {
                val folder = context.noBackupFilesDir
                val path = gate.connect(address, folder)
                synchronized(this) {
                    if (closed) return@thread
                    handle = Rdp.open(folder.path, path.path, door.user, door.password, door.fingerprint, 1920, 1080, listener)
                    if (handle == 0L) throw IOException("no client")
                    Rdp.surface(handle, surface)
                    if (saving) Rdp.send(handle, Rdp.KIND_SAVE, 1, 0, 0, 0)
                    if (!watched) Rdp.send(handle, Rdp.KIND_WATCH, 0, 0, 0, 0)
                }
            } catch (_: GateClient.WrongLaptop) {
                ended(Ending.WRONG_LAPTOP)
            } catch (e: Exception) {
                Log.i(TAG, "no connection: ${e.javaClass.simpleName}") // the message has the address in it
                ended(Ending.LOST)
            }
        }
    }

    /** Null before the surface goes away: nothing draws on it once this returns. */
    fun show(on: Surface?) = synchronized(this) {
        surface = on
        if (handle != 0L) Rdp.surface(handle, on)
    }

    private fun send(kind: Int, a: Int, b: Int = 0, x: Int = 0, y: Int = 0) = synchronized(this) {
        if (handle != 0L) Rdp.send(handle, kind, a, b, x, y)
    }

    override fun touch(what: Int, finger: Int, x: Int, y: Int) = send(Rdp.KIND_TOUCH, what, finger, x, y)
    override fun mouse(flags: Int, x: Int, y: Int) = send(Rdp.KIND_MOUSE, flags, 0, x, y)
    override fun key(scancode: Int, down: Boolean) = send(Rdp.KIND_KEY, scancode, if (down) 1 else 0)
    override fun unicode(char: Char, down: Boolean) = send(Rdp.KIND_UNICODE, char.code, if (down) 1 else 0)

    override fun watch(on: Boolean) {
        synchronized(this) { watched = on }
        send(Rdp.KIND_WATCH, if (on) 1 else 0)
    }

    override fun close() {
        val old = synchronized(this) {
            closed = true
            // The surface may go away before the connection does
            if (handle != 0L) Rdp.surface(handle, null)
            handle.also { handle = 0L }
        }
        // Waits for the connection to be gone, so not here
        thread(name = "screen-close") {
            if (old != 0L) Rdp.close(old)
            gate.close()
        }
    }

    private companion object {
        const val TAG = "KDE/LaptopScreen"
    }
}
