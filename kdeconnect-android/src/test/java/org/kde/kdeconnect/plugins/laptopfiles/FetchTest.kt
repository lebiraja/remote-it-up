/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopfiles

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

class FetchTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun partFile(name: String = "one.part"): File = File(tempDir.root, name)

    @Test
    fun breaksAndResumesAtRightOffset() {
        val full = "0123456789abcdef".encodeToByteArray()
        val part = partFile()
        val fetch = Fetch(part)

        // First piece stops early after 6 bytes (EOF before expected 16).
        val firstState = fetch.onFile(
            size = full.size.toLong(),
            modified = 1000L,
            pieceOffset = 0L,
            stream = ByteArrayInputStream(full.copyOfRange(0, 6)),
        )
        assertEquals(Fetch.State.Waiting, firstState)
        assertEquals(6L, fetch.offset)
        assertArrayEquals(full.copyOfRange(0, 6), part.readBytes())

        // Second piece throws mid-stream after 4 more bytes -> keeps 10 bytes, still Waiting.
        val throwingStream = object : InputStream() {
            private var pos = 0
            override fun read(): Int {
                if (pos >= 4) throw IOException("link dropped")
                return full[6 + pos++].toInt() and 0xff
            }
        }
        val secondState = fetch.onFile(
            size = full.size.toLong(),
            modified = 1000L,
            pieceOffset = fetch.offset,
            stream = throwingStream,
        )
        assertEquals(Fetch.State.Waiting, secondState)
        assertEquals(10L, fetch.offset)
        assertArrayEquals(full.copyOfRange(0, 10), part.readBytes())

        // Final piece delivers remaining 6 bytes, then matching sha256 marks Done.
        val runningState = fetch.onFile(
            size = full.size.toLong(),
            modified = 1000L,
            pieceOffset = fetch.offset,
            stream = ByteArrayInputStream(full.copyOfRange(10, full.size)),
        )
        assertEquals(Fetch.State.Running(16L, 16L), runningState)
        val doneState = fetch.onDone(sha256(full))
        assertEquals(Fetch.State.Done, doneState)
        assertArrayEquals(full, part.readBytes())
    }

    @Test
    fun changedStartsAgainAtZero() {
        val part = partFile()
        val fetch = Fetch(part)

        fetch.onFile(10L, 1000L, 0L, ByteArrayInputStream("0123".encodeToByteArray()))
        assertEquals(4L, fetch.offset)
        assertTrue(part.exists())

        val afterError = fetch.onError(Fetch.REASON_CHANGED)
        assertEquals(Fetch.State.Waiting, afterError)
        assertEquals(0L, fetch.offset)
        assertFalse(part.exists())

        val newData = "abcdef".encodeToByteArray()
        fetch.onFile(newData.size.toLong(), 2000L, 0L, ByteArrayInputStream(newData))
        assertEquals(Fetch.State.Done, fetch.onDone(sha256(newData)))
        assertArrayEquals(newData, part.readBytes())
    }

    @Test
    fun mismatchedMetaOnResumeResetsToZero() {
        val part = partFile()
        val fetch = Fetch(part, expectedSize = 10L, modified = 1000L)
        fetch.onFile(10L, 1000L, 0L, ByteArrayInputStream("0123".encodeToByteArray()))
        assertEquals(4L, fetch.offset)

        val state = fetch.onFile(12L, 2000L, 4L, ByteArrayInputStream("456789ab".encodeToByteArray()))
        assertEquals(Fetch.State.Waiting, state)
        assertEquals(0L, fetch.offset)
        assertFalse(part.exists())
    }

    @Test
    fun wrongChecksumIsNotDone() {
        val data = "hello world".encodeToByteArray()
        val part = partFile()
        val fetch = Fetch(part)

        fetch.onFile(data.size.toLong(), 1000L, 0L, ByteArrayInputStream(data))
        val state = fetch.onDone("0".repeat(64))
        assertFalse(state is Fetch.State.Done)
        assertEquals(Fetch.State.Failed(Fetch.REASON_CHECKSUM), state)
        assertFalse(part.exists())
    }

    @Test
    fun incompleteSizeOnDoneIsNotDone() {
        val part = partFile()
        val fetch = Fetch(part)
        fetch.onFile(10L, 1000L, 0L, ByteArrayInputStream("12345".encodeToByteArray()))
        val state = fetch.onDone(sha256("12345".encodeToByteArray()))
        assertFalse(state is Fetch.State.Done)
        assertEquals(Fetch.State.Failed(Fetch.REASON_SIZE_MISMATCH), state)
    }

    @Test
    fun resumeAfterNewFetchObjectReadsExistingPartForDigest() {
        val full = ByteArray(150_000) { (it % 251).toByte() }
        val part = partFile()
        val first = Fetch(part)

        val split = 90_000
        assertEquals(
            Fetch.State.Waiting,
            first.onFile(full.size.toLong(), 5000L, 0L, ByteArrayInputStream(full.copyOfRange(0, split))),
        )
        assertEquals(split.toLong(), first.offset)

        // Simulate restart: brand-new Fetch pointing at the existing .part file.
        val resumed = Fetch(part, expectedSize = full.size.toLong(), modified = 5000L)
        assertEquals(Fetch.State.Waiting, resumed.state)
        assertEquals(split.toLong(), resumed.offset)

        resumed.onFile(
            full.size.toLong(),
            5000L,
            resumed.offset,
            ByteArrayInputStream(full.copyOfRange(split, full.size)),
        )
        assertEquals(Fetch.State.Done, resumed.onDone(sha256(full)))
        assertArrayEquals(full, part.readBytes())
    }

    @Test
    fun sizeZeroTransfersCleanly() {
        val empty = ByteArray(0)
        val part = partFile()
        val fetch = Fetch(part)

        val running = fetch.onFile(0L, 1234L, 0L, null)
        assertEquals(Fetch.State.Running(0L, 0L), running)
        assertTrue(part.exists())
        assertEquals(0L, part.length())

        val done = fetch.onDone(sha256(empty))
        assertEquals(Fetch.State.Done, done)
    }

    @Test
    fun sanitizesFileNames() {
        assertEquals("report_2027_.pdf", Fetch.sanitizeFileName("docs/2027/report:2027?.pdf"))
        assertEquals("passwd", Fetch.sanitizeFileName("../../etc/passwd"))
        assertEquals("a_b_c.txt", Fetch.sanitizeFileName("dir\\a*b|c.txt"))
        assertEquals("file", Fetch.sanitizeFileName(".."))
        assertEquals("file", Fetch.sanitizeFileName("/"))
    }
}
