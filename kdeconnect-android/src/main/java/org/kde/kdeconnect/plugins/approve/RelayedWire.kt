/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A byte stream carried in packets. [send] gets each chunk to send, or null once this side closes. */
class RelayedWire(
    private val idleSeconds: Long = 5,
    private val near: () -> Boolean = { false },
    private val send: (ByteArray?) -> Unit,
) : Wire {
    private val chunks = LinkedBlockingQueue<ByteArray>(MAX_CHUNKS)
    @Volatile private var patient = false
    @Volatile private var ended = false

    /** Data from the laptop. An overfull queue ends the session. */
    fun feed(data: ByteArray) {
        if (data.isNotEmpty() && !chunks.offer(data)) end()
    }

    /** The laptop hung up, or the link is gone. */
    fun end() {
        ended = true
        chunks.offer(END)
    }

    override fun isNear() = near()

    override fun waitForPerson() {
        patient = true
    }

    override fun close() {
        if (!ended) send(null)
        end()
    }

    override val output = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()))
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (ended) throw IOException("closed")
            send(b.copyOfRange(off, off + len))
        }
    }

    override val input = object : InputStream() {
        private var chunk = END
        private var at = 0

        /** False at the end of the stream. */
        private fun fill(): Boolean {
            while (at == chunk.size) {
                if (ended && chunks.isEmpty()) return false
                val next = if (patient) chunks.take() else chunks.poll(idleSeconds, TimeUnit.SECONDS)
                chunk = next ?: throw IOException("timed out")
                at = 0
            }
            return true
        }

        override fun read(): Int = if (fill()) chunk[at++].toInt() and 0xff else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            val n = minOf(len, chunk.size - at)
            chunk.copyInto(b, off, at, at + n)
            at += n
            return n
        }
    }

    private companion object {
        const val MAX_CHUNKS = 64
        val END = ByteArray(0)
    }
}
