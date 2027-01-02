/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Takes the phone's seat at the relay, seals the connection with the laptop and keeps trying while
 * it is wanted. See docs/away/protocol.md. Everything about the state happens on one thread, [work].
 */
internal class Carrier(
    private val url: String,
    private val client: OkHttpClient,
    private val pairing: Pairing,
    private val events: Events,
    /** Whether Android reached the internet on the network in use */
    private val online: () -> Boolean = { false },
) {
    class Pairing(val key: PrivateKey, val own: Certificate, val laptop: Certificate, val ownId: String, val laptopId: String)

    interface Events {
        fun onLine(line: AwayState.Line, problem: AwayState.Problem?)

        /** The laptop is there and proven. [link] carries the packets. Called on its own thread. */
        fun onLinked(mux: Mux, link: Mux.Stream)

        /** What the laptop said before it left. */
        fun onGoodbye(why: String)
    }

    private val work = Executors.newSingleThreadScheduledExecutor { Thread(it, "away-carrier").apply { isDaemon = true } }
    private var wanted = false
    private var socket: WebSocket? = null
    private var inbox: Inbox? = null
    private var tries = 0
    private var later: ScheduledFuture<*>? = null
    private var pulse: ScheduledFuture<*>? = null
    private var heard = 0L

    private val announced = HashMap<Int, Pair<Frame.Kind, Long>>()

    @Volatile var mux: Mux? = null
        private set

    /** The laptop may open a stream to this local port, once. */
    fun announce(port: Int, kind: Frame.Kind, ms: Long) = synchronized(announced) {
        val now = System.nanoTime() / 1_000_000
        announced.values.removeAll { it.second < now }
        announced[port] = kind to now + ms
    }

    private fun enter(port: Int, kind: Frame.Kind): ((Mux.Stream) -> Unit)? {
        val (promised, until) = synchronized(announced) { announced.remove(port) } ?: return null
        if (promised != kind || until < System.nanoTime() / 1_000_000) return null
        return { stream ->
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000)
                Mux.bridge(stream, socket)
            } catch (_: IOException) {
                stream.close()
                socket.close()
            }
        }
    }

    fun start() = work.execute {
        if (!wanted) {
            wanted = true
            tries = 0
            call()
        }
    }

    /** Ends it for good. The carrier is not used again. */
    fun stop(why: String) {
        work.execute {
            wanted = false
            mux?.leave(why)
            // Not cancelled: the goodbye may still be in its queue, and it ends the permission on the laptop
            socket?.close(1000, null)
            socket = null
            drop()
            events.onLine(AwayState.Line.IDLE, null)
            work.shutdown()
        }
    }

    /** Another network: the old line is dead, even if nobody told it yet. */
    fun networkChanged() = run {
        if (wanted) {
            Log.i(TAG, "another network")
            tries = 0
            drop()
            call()
        }
    }

    private fun run(action: () -> Unit) {
        try {
            work.execute(action)
        } catch (_: java.util.concurrent.RejectedExecutionException) { // stopped
        }
    }

    private fun drop() {
        later?.cancel(false)
        pulse?.cancel(false)
        mux?.close()
        mux = null
        inbox?.end()
        inbox = null
        socket?.cancel()
        socket = null
    }

    private fun call() {
        events.onLine(AwayState.Line.CONNECTING, null)
        val request = Request.Builder().url(url).build()
        socket = client.newWebSocket(request, Listener())
    }

    private fun failed(problem: AwayState.Problem) {
        Log.i(TAG, "line lost: $problem")
        drop()
        if (!wanted) return
        if (problem == AwayState.Problem.NOT_ALLOWED || problem == AwayState.Problem.DAILY_LIMIT || problem == AwayState.Problem.WRONG_DEVICE) {
            wanted = false // trying again cannot help
            events.onLine(AwayState.Line.IDLE, problem)
            return
        }
        events.onLine(AwayState.Line.CONNECTING, problem)
        val seconds = minOf(60L, 1L shl minOf(tries++, 6))
        later = work.schedule(::call, seconds * 1000 + Random.nextLong(500), TimeUnit.MILLISECONDS)
    }

    private inner class Listener : WebSocketListener() {
        private fun mine(ws: WebSocket, action: () -> Unit) = run { if (ws === socket) action() }

        override fun onOpen(webSocket: WebSocket, response: Response) = mine(webSocket) {
            heard = System.nanoTime()
            events.onLine(AwayState.Line.WAITING_FOR_LAPTOP, null)
            var asked = false
            pulse = work.scheduleWithFixedDelay({
                val silent = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - heard)
                if (asked && silent >= IDLE_PING_S) failed(AwayState.Problem.RELAY_SILENT)
                else {
                    asked = silent >= IDLE_PING_S / 2
                    if (asked) webSocket.send("ping")
                }
            }, IDLE_PING_S, IDLE_PING_S, TimeUnit.SECONDS)
        }

        override fun onMessage(webSocket: WebSocket, text: String) = mine(webSocket) {
            heard = System.nanoTime()
            if (text == "pong") return@mine
            val note = try {
                JSONObject(text)
            } catch (_: JSONException) {
                return@mine failed(AwayState.Problem.RELAY_SILENT)
            }
            // A second copy of this app with the same key cannot exist, so this is our own newer call.
            if (note.optBoolean("replaced") || note.optInt("v") != 1) return@mine failed(AwayState.Problem.RELAY_SILENT)
            mux?.close()
            mux = null
            inbox?.end()
            inbox = null
            if (note.isNull("link")) {
                events.onLine(AwayState.Line.WAITING_FOR_LAPTOP, null)
            } else {
                // 32 bits without a sign
                begin(webSocket, note.getLong("link").toInt())
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            // Right here, not on [work]: the order must stay, and nothing waits.
            heard = System.nanoTime()
            if (webSocket === socket) inbox?.put(bytes)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = mine(webSocket) { failed(AwayState.Problem.RELAY_SILENT) }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val code = response?.code
            val body = if (code != null && code != 403 && code != 429) runCatching { response.peekBody(4096).string() }.getOrDefault("") else ""
            mine(webSocket) { failed(problemOf(code, body, t, online)) }
        }
    }

    private fun begin(ws: WebSocket, link: Int) {
        val arriving = Inbox(link).also { inbox = it }
        thread(name = "away-link", isDaemon = true) {
            val seal = Seal(arriving, Outbox(ws, link), pairing.key, pairing.own, pairing.laptop)
            // The laptop may have gone just now. Then the relay says so, or this ends the waiting.
            val patience = work.schedule({ arriving.end() }, PATIENCE_S, TimeUnit.SECONDS)
            try {
                seal.handshake()
                lateinit var mine: Mux
                mine = Mux(seal.input, seal.output, pairing.ownId, pairing.laptopId, ::enter) { goodbye, error ->
                    if (error != null) Log.i(TAG, "connection ended: ${error.javaClass.simpleName}: ${error.message}")
                    if (goodbye != null) events.onGoodbye(goodbye)
                    run {
                        if (mux === mine) {
                            mux = null
                            // The relay line is fine, only the inner one broke. A new call gives both a new link.
                            if (wanted) failed(AwayState.Problem.LAPTOP_SILENT)
                        }
                    }
                }
                mine.start()
                patience.cancel(false)
                run {
                    if (inbox === arriving) {
                        mux = mine
                        tries = 0
                        events.onLine(AwayState.Line.CONNECTED, null)
                        thread(name = "away-linked", isDaemon = true) {
                            try {
                                events.onLinked(mine, mine.open(0, Frame.Kind.LINK))
                            } catch (_: IOException) { // over already
                            }
                        }
                    } else {
                        mine.close()
                    }
                }
            } catch (e: IOException) {
                patience.cancel(false)
                run {
                    if (inbox === arriving) {
                        failed(if (e is Seal.WrongLaptop || (e is SSLException && e !is javax.net.ssl.SSLHandshakeException)) AwayState.Problem.WRONG_DEVICE else AwayState.Problem.LAPTOP_SILENT)
                    }
                }
            }
        }
    }

    /** What arrives for one link. Its size is bounded by the credit inside. */
    private class Inbox(private val link: Int) : InputStream() {
        private val pieces = LinkedBlockingQueue<ByteString>()
        private var piece: ByteBuffer = ByteBuffer.allocate(0)
        private var over = false

        fun put(message: ByteString) {
            if (message.size > 4 && ByteBuffer.wrap(message.substring(0, 4).toByteArray()).int == link) pieces.put(message)
        }

        fun end() = pieces.put(ByteString.EMPTY)

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (!piece.hasRemaining()) {
                if (over) return -1
                val next = pieces.take()
                if (next.size == 0) over = true else piece = next.asByteBuffer().apply { position(4) }
            }
            return minOf(len, piece.remaining()).also { piece.get(b, off, it) }
        }

        override fun close() = end()
    }

    private class Outbox(private val ws: WebSocket, link: Int) : OutputStream() {
        private val head = ByteBuffer.allocate(4).putInt(link).array()

        override fun write(b: Int) = write(byteArrayOf(b.toByte()))

        override fun write(b: ByteArray, off: Int, len: Int) {
            // OkHttp queues without limit and does not tell when it has room again.
            // A short queue keeps a click from waiting behind a file.
            while (ws.queueSize() > MAX_QUEUE) Thread.sleep(4)
            val message = head.copyOf(4 + len)
            b.copyInto(message, 4, off, off + len)
            if (!ws.send(message.toByteString())) throw IOException("line closed")
        }
    }

    private companion object {
        const val TAG = "KDE/AwayCarrier"
        const val IDLE_PING_S = 60L
        const val PATIENCE_S = 15L
        const val MAX_QUEUE = 32 * 1024L
    }
}

/** Why the call to the relay failed. [code] and [body] are what it answered, if it did. */
internal fun problemOf(code: Int?, body: String, t: Throwable, online: () -> Boolean): AwayState.Problem = when {
    code == 403 -> AwayState.Problem.NOT_ALLOWED
    code == 429 || "1027" in body -> AwayState.Problem.DAILY_LIMIT
    (t is UnknownHostException || t is ConnectException) && !online() -> AwayState.Problem.NO_INTERNET
    else -> AwayState.Problem.RELAY_SILENT
}
