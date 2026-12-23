/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import kotlin.concurrent.thread

class RelayedWireTest {
    private val sent = mutableListOf<ByteArray?>()
    private val wire = RelayedWire(idleSeconds = 1) { sent += it }

    @Test
    fun joinsChunksAndEnds() {
        wire.feed(byteArrayOf(1, 2, 3))
        wire.feed(byteArrayOf(-1, 5))
        wire.end()
        val all = ByteArray(5).also { DataInputStream(wire.input).readFully(it) }
        assertArrayEquals(byteArrayOf(1, 2, 3, -1, 5), all)
        assertEquals(-1, wire.input.read())
        assertEquals(-1, wire.input.read())
    }

    @Test
    fun silentLaptopTimesOutUntilAPersonIsAsked() {
        assertThrows(IOException::class.java) { wire.input.read() }
        wire.waitForPerson()
        thread { Thread.sleep(1500); wire.end() }
        assertEquals(-1, wire.input.read())
    }

    @Test
    fun closeIsSentOnceAndOnlyByTheSideThatCloses() {
        wire.output.write(byteArrayOf(7))
        wire.close()
        wire.close()
        assertEquals(2, sent.size)
        assertEquals(null, sent[1])
        assertThrows(IOException::class.java) { wire.output.write(1) }

        val other = mutableListOf<ByteArray?>()
        RelayedWire { other += it }.apply { end(); close() }
        assertEquals(0, other.size)
    }

    @Test
    fun floodEndsTheSession() {
        repeat(100) { wire.feed(byteArrayOf(1)) }
        assertThrows(IOException::class.java) { wire.output.write(1) }
    }
}
