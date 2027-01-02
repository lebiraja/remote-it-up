/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/** The frames inside the sealed connection. See docs/away/protocol.md, section 1. Keep in sync with away/carrier/src/frame.rs. */
internal class Frame(val type: Int, val stream: Int, val content: ByteArray) {
    enum class Kind { LINK, LIVE, BULK }

    fun bytes(): ByteArray = ByteBuffer.allocate(HEAD + content.size)
        .put(type.toByte()).put(0).putShort(content.size.toShort()).putInt(stream).put(content).array()

    val number: Int get() = ByteBuffer.wrap(content).int

    companion object {
        const val HEAD = 8
        const val MAX_CONTENT = 16 * 1024
        const val WINDOW = 1024 * 1024

        const val HELLO = 1
        const val OPEN = 2
        const val DATA = 3
        const val CREDIT = 4
        const val FIN = 5
        const val RESET = 6
        const val PING = 7
        const val PONG = 8
        const val BYE = 9

        const val OVER: Byte = 0
        const val REFUSED: Byte = 1

        fun open(stream: Int, port: Int, kind: Kind) =
            Frame(OPEN, stream, ByteBuffer.allocate(3).putShort(port.toShort()).put(kind.ordinal.toByte()).array())

        fun credit(stream: Int, n: Int) = Frame(CREDIT, stream, ByteBuffer.allocate(4).putInt(n).array())

        fun read(from: InputStream): Frame {
            val head = ByteArray(HEAD)
            val data = DataInputStream(from)
            data.readFully(head)
            val buffer = ByteBuffer.wrap(head)
            val type = buffer.get().toInt()
            val second = buffer.get().toInt()
            val length = buffer.short.toInt() and 0xffff
            val stream = buffer.int
            if (length > MAX_CONTENT || second != 0 || stream < 0) throw IOException("frame header")
            if ((type == HELLO || type in PING..BYE) != (stream == 0)) throw IOException("stream number")
            val fits = when (type) {
                HELLO, BYE -> true
                OPEN -> length == 3
                DATA -> length > 0
                CREDIT -> length == 4
                FIN -> length == 0
                RESET -> length == 1
                PING, PONG -> length == 8
                else -> false
            }
            if (!fits) throw IOException("frame type or length")
            return Frame(type, stream, ByteArray(length).also(data::readFully))
        }
    }
}
