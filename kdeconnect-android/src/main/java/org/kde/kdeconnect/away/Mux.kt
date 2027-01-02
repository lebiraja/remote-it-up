/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * Many streams in one sealed connection, with credit for each and the urgent ones first.
 * This is the phone's side: see docs/away/protocol.md, and away/carrier/src/mux.rs for the laptop's.
 * One lock guards everything. Nothing that can block is done while holding it, except waiting on it.
 */
internal class Mux(
    private val from: InputStream,
    private val to: OutputStream,
    private val ownId: String,
    private val laptopId: String,
    /** Decides where a stream from the laptop leads. Null refuses it. */
    private val enter: (port: Int, kind: Frame.Kind) -> ((Stream) -> Unit)?,
    /** Called once, with what the laptop said before it left, or the error. */
    private val onEnd: (goodbye: String?, error: IOException?) -> Unit,
) : Closeable {
    private val lock = Object()
    private val control = ArrayDeque<Frame>()
    private val lanes = List(Frame.Kind.entries.size) { ArrayDeque<Frame>() }
    private val streams = HashMap<Int, Stream>()
    private var nextOwn = 1
    private var lastTheirs = 0
    private var ended = false
    private var leaving = false
    private var heard = now()
    private var busy = now()
    private var asked = 0L // 0: no ping is out

    /** There and back in ms, 0 while unknown */
    @Volatile var delay = 0
        private set
    @Volatile var bytes = 0L
        private set

    /** Blocks for the greeting, then works on its own threads. */
    fun start() {
        to.write(Frame(Frame.HELLO, 0, JSONObject().put("v", 1).put("device", ownId).toString().toByteArray()).bytes())
        to.flush()
        val hello = Frame.read(from)
        if (hello.type != Frame.HELLO) throw IOException("no hello")
        val said = try {
            JSONObject(String(hello.content))
        } catch (e: org.json.JSONException) {
            throw IOException("no hello", e)
        }
        if (said.optInt("v") != 1 || said.optString("device") != laptopId) throw IOException("another device or version")
        thread(name = "away-read", isDaemon = true) { guarded(::read) }
        thread(name = "away-write", isDaemon = true) { guarded(::write) }
        thread(name = "away-pulse", isDaemon = true) { guarded(::pulse) }
    }

    private fun guarded(work: () -> Unit) {
        try {
            work()
        } catch (e: IOException) {
            end(null, e)
        } catch (_: InterruptedException) {
            end(null, null)
        }
    }

    fun open(port: Int, kind: Frame.Kind): Stream = synchronized(lock) {
        if (ended || leaving) throw IOException("over")
        if (streams.size >= MAX_STREAMS) throw IOException("too many streams")
        val id = nextOwn
        nextOwn += 2
        say(Frame.open(id, port, kind))
        busy = now()
        Stream(id, kind).also { streams[id] = it }
    }

    /** A connected socket that leads to this port of the laptop. */
    fun dial(port: Int, kind: Frame.Kind): Socket {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { door ->
            val own = Socket()
            try {
                own.connect(door.localSocketAddress)
                // Another app may have been quicker. Then that one is turned away.
                door.soTimeout = 2000
                while (true) {
                    val inside = door.accept()
                    if (inside.port == own.localPort) {
                        bridge(open(port, kind), inside)
                        return own
                    }
                    inside.close()
                }
            } catch (e: IOException) {
                own.close()
                throw e
            }
        }
    }

    /** For code that connects by itself: the address works once, for a few seconds. */
    fun address(port: Int, kind: Frame.Kind): InetSocketAddress {
        val door = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        door.soTimeout = 5000
        thread(name = "away-door", isDaemon = true) {
            try {
                val inside = door.use { it.accept() }
                try {
                    bridge(open(port, kind), inside)
                } catch (e: IOException) {
                    inside.close()
                }
            } catch (_: SocketTimeoutException) {
            } catch (_: IOException) {
            }
        }
        return door.localSocketAddress as InetSocketAddress
    }

    /** Says goodbye first, if the line still works. */
    fun leave(why: String) {
        synchronized(lock) {
            if (ended || leaving) return
            leaving = true
            control.addLast(Frame(Frame.BYE, 0, JSONObject().put("why", why).toString().toByteArray()))
            lock.notifyAll()
            val until = now() + 1000
            while (!ended && now() < until) lock.wait(maxOf(1, until - now()))
        }
        close()
    }

    override fun close() = end(null, null)

    private fun end(goodbye: String?, error: IOException?) {
        synchronized(lock) {
            if (ended) return
            ended = true
            streams.values.forEach { it.broken = true }
            streams.clear()
            lock.notifyAll()
        }
        closeQuietly(from)
        closeQuietly(to)
        onEnd(goodbye, error)
    }

    /** Only with [lock] held. */
    private fun say(frame: Frame) {
        if (control.size > 4096) throw IOException("too many answers")
        control.addLast(frame)
        lock.notifyAll()
    }

    private fun write() {
        while (true) {
            val frame = synchronized(lock) {
                while (!ended && control.isEmpty() && lanes.all { it.isEmpty() }) lock.wait()
                if (ended) return
                (control.removeFirstOrNull() ?: lanes.first { it.isNotEmpty() }.removeFirst()).also { lock.notifyAll() }
            }
            val out = frame.bytes()
            to.write(out)
            to.flush()
            count(out.size)
            if (frame.type == Frame.BYE) return end(null, null)
        }
    }

    private fun read() {
        while (true) {
            val frame = Frame.read(from)
            count(frame.content.size + Frame.HEAD)
            if (frame.type == Frame.BYE) {
                val why = try {
                    JSONObject(String(frame.content)).optString("why")
                } catch (_: org.json.JSONException) {
                    ""
                }
                return end(why, null)
            }
            val begin = synchronized(lock) { handle(frame) }
            begin?.invoke()
        }
    }

    private fun handle(frame: Frame): (() -> Unit)? {
        heard = now()
        val id = frame.stream
        when (frame.type) {
            Frame.OPEN -> {
                if (id % 2 != 0 || id <= lastTheirs) throw IOException("used stream number")
                lastTheirs = id
                busy = heard
                val content = ByteBuffer.wrap(frame.content)
                val port = content.short.toInt() and 0xffff
                val kind = Frame.Kind.entries.getOrNull(content.get().toInt()) ?: throw IOException("stream kind")
                if ((kind == Frame.Kind.LINK) != (port == 0)) throw IOException("port")
                // The link is the phone's to open.
                val door = if (kind == Frame.Kind.LINK || streams.size >= MAX_STREAMS) null else enter(port, kind)
                if (door == null) {
                    say(Frame(Frame.RESET, id, byteArrayOf(Frame.REFUSED)))
                    return null
                }
                val stream = Stream(id, kind).also { streams[id] = it }
                return { thread(name = "away-door", isDaemon = true) { door(stream) } }
            }
            Frame.DATA -> {
                if (frame.content.size > 1024) busy = heard
                val stream = streams[id]
                if (stream != null) stream.arrived(frame.content)
                else if (if (id % 2 == 1) id >= nextOwn else id > lastTheirs) throw IOException("unknown stream")
            }
            Frame.CREDIT -> streams[id]?.let {
                it.credit += frame.number.toLong() and 0xffffffffL
                if (it.credit > Frame.WINDOW) throw IOException("too much credit")
                lock.notifyAll()
            }
            Frame.FIN -> streams[id]?.let {
                it.finished = true
                it.forgetIfDone()
                lock.notifyAll()
            }
            Frame.RESET -> streams.remove(id)?.let {
                it.broken = true
                lock.notifyAll()
            }
            Frame.PING -> say(Frame(Frame.PONG, 0, frame.content))
            Frame.PONG -> if (asked != 0L) {
                delay = (now() - ByteBuffer.wrap(frame.content).long).toInt().coerceAtLeast(1)
                asked = 0
            }
            else -> throw IOException("second hello")
        }
        return null
    }

    /** Looks for signs of life, but only while something is in use. Otherwise it sleeps. */
    private fun pulse() {
        synchronized(lock) {
            var next = 0L
            while (!ended) {
                val inUse = asked != 0L || now() - busy < 30_000 || streams.values.any { it.kind != Frame.Kind.LINK }
                if (!inUse) {
                    lock.wait()
                    continue
                }
                if (now() < next) {
                    lock.wait(maxOf(1, next - now()))
                    continue
                }
                next = now() + PING_MS
                if (asked == 0L) {
                    asked = now()
                    say(Frame(Frame.PING, 0, ByteBuffer.allocate(8).putLong(asked).array()))
                } else if (now() - asked >= DEAD_MS && now() - heard >= DEAD_MS) {
                    throw IOException("silence")
                }
            }
        }
    }

    private fun count(n: Int) = synchronized(lock) { bytes += n }

    /** One stream. Closing it before both sides have finished resets it. */
    inner class Stream(val id: Int, val kind: Frame.Kind) : Closeable {
        internal var credit = Frame.WINDOW.toLong()
        internal var finished = false // by the laptop
        internal var broken = false
        private var allowed = Frame.WINDOW
        private var owed = 0
        private var done = false // by this side
        private val inbox = ArrayDeque<ByteArray>()
        private var at = 0

        internal fun arrived(data: ByteArray) {
            if (finished) throw IOException("data after the end")
            allowed -= data.size
            if (allowed < 0) throw IOException("more than the credit")
            inbox.addLast(data)
            lock.notifyAll()
        }

        internal fun forgetIfDone() {
            if (done && finished) streams.remove(id)
        }

        /** A file beside a picture keeps little under way, so that the picture does not wait behind it. */
        private fun room(): Int {
            val limit = if (kind == Frame.Kind.BULK && streams.values.any { it.kind == Frame.Kind.LIVE }) BULK_BESIDE_LIVE else Frame.WINDOW
            return minOf(credit, limit - (Frame.WINDOW - credit), Frame.MAX_CONTENT.toLong()).toInt()
        }

        val input: InputStream = object : InputStream() {
            override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

            override fun read(b: ByteArray, off: Int, len: Int): Int = synchronized(lock) {
                if (len == 0) return 0
                while (inbox.isEmpty()) {
                    if (broken) throw IOException("stream reset")
                    if (finished) return -1
                    lock.wait()
                }
                val piece = inbox.first()
                val n = minOf(len, piece.size - at)
                piece.copyInto(b, off, at, at + n)
                at += n
                if (at == piece.size) {
                    inbox.removeFirst()
                    at = 0
                }
                owed += n
                if (owed >= GRANT && !broken && !finished && !ended) {
                    allowed += owed
                    say(Frame.credit(id, owed))
                    owed = 0
                }
                n
            }

            override fun available(): Int = synchronized(lock) { inbox.sumOf { it.size } - at }
            override fun close() = this@Stream.close()
        }

        val output: OutputStream = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()))

            override fun write(b: ByteArray, off: Int, len: Int) {
                var sent = 0
                while (sent < len) synchronized(lock) {
                    val lane = lanes[kind.ordinal]
                    while (!broken && !done && (room() <= 0 || lane.size >= QUEUE)) lock.wait()
                    if (broken || done) throw IOException("stream over")
                    val n = minOf(room(), len - sent)
                    credit -= n
                    lane.addLast(Frame(Frame.DATA, id, b.copyOfRange(off + sent, off + sent + n)))
                    lock.notifyAll()
                    sent += n
                }
            }

            override fun close() = finish()
        }

        /** Nothing more from this side. What was written still arrives. */
        fun finish() = synchronized(lock) {
            if (!done && !broken) {
                done = true
                lanes[kind.ordinal].addLast(Frame(Frame.FIN, id, ByteArray(0)))
                forgetIfDone()
                lock.notifyAll()
            }
        }

        override fun close() = synchronized(lock) {
            if (streams.remove(id) != null) {
                broken = true
                lanes[kind.ordinal].removeAll { it.stream == id }
                control.addLast(Frame(Frame.RESET, id, byteArrayOf(Frame.OVER)))
                lock.notifyAll()
            }
        }
    }

    companion object {
        private const val MAX_STREAMS = 32
        private const val BULK_BESIDE_LIVE = 128 * 1024
        private const val GRANT = 32 * 1024
        private const val QUEUE = 4
        private const val PING_MS = 5000L
        private const val DEAD_MS = 10_000L

        private fun now() = System.nanoTime() / 1_000_000

        private fun closeQuietly(what: Closeable) = try {
            what.close()
        } catch (_: IOException) {
        }

        /** Carries everything between a stream and a local socket, each direction to its own end. */
        fun bridge(stream: Stream, socket: Socket) {
            socket.tcpNoDelay = true
            val left = java.util.concurrent.atomic.AtomicInteger(2)
            fun carry(name: String, from: () -> InputStream, to: () -> OutputStream, finish: () -> Unit) = thread(name = name, isDaemon = true) {
                val clean = try {
                    val source = from()
                    val sink = to()
                    val buffer = ByteArray(Frame.MAX_CONTENT)
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        sink.write(buffer, 0, n)
                        sink.flush()
                    }
                    finish()
                    true
                } catch (_: IOException) {
                    false
                }
                if (!clean || left.decrementAndGet() == 0) {
                    stream.close()
                    closeQuietly(socket)
                }
            }
            carry("away-out", { socket.getInputStream() }, { stream.output }, stream::finish)
            carry("away-in", { stream.input }, { socket.getOutputStream() }, socket::shutdownOutput)
        }
    }
}
