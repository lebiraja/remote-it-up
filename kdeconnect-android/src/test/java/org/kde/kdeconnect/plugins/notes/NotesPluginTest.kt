/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.notes

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.NetworkPacket
import org.robolectric.Robolectric
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class NotesPluginTest {
    /** Stands in for Edge Notes, with the columns of the contract. */
    class FakeNotes : ContentProvider() {
        var failure: RuntimeException? = null
        var segments = """[{"start":0,"end":900,"speaker":"Asha","language":null,"text":"Hello"}]"""
        var summary: String? = "Short"
        var audio: File? = null
        var answersCalls = true
        var askedKeys: List<String>? = null
        var openCursors = 0
        var readOnMainThread = false

        private fun begin() {
            readOnMainThread = readOnMainThread || Looper.getMainLooper().isCurrentThread
            failure?.let { throw it }
        }

        private fun cursor(vararg columns: String) = object : MatrixCursor(columns) {
            init { openCursors++ }
            override fun close() {
                if (!isClosed) openCursors--
                super.close()
            }
        }

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
            begin()
            if (uri.pathSegments.size == 1) {
                return cursor("key", "status", "revision", "audioBytes").apply {
                    addRow(arrayOf<Any?>("1-100", "done", "a", 5L))
                    addRow(arrayOf<Any?>("2-200", "working", "b", 0L))
                }
            }
            return cursor("key", "revision", "title", "createdAt", "durationMs", "status", "summary", "segments").apply {
                if (uri.lastPathSegment == "1-100") {
                    addRow(arrayOf<Any?>("1-100", "a", "Talk", 100L, 900L, "done", summary, segments))
                }
            }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            begin()
            assertEquals("/notes/1-100/audio", uri.path)
            assertEquals("r", mode)
            return ParcelFileDescriptor.open(audio ?: throw FileNotFoundException(), ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            begin()
            assertEquals("withdrawn", method)
            askedKeys = extras!!.getStringArray("keys")!!.toList()
            return if (answersCalls) Bundle().apply { putStringArray("keys", arrayOf("2-200", "3-300")) } else null
        }

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val sent = LinkedBlockingQueue<NetworkPacket>()
    private var sendAudio: (NetworkPacket) -> Boolean = { true }
    private val device = mockk<Device> {
        every { deviceId } returns "laptop"
        every { sendPacket(any()) } answers { sent += arg<NetworkPacket>(0) }
        every { sendPacketBlocking(any(), any(), true) } answers {
            val np = arg<NetworkPacket>(0)
            sent += np
            sendAudio(np)
        }
    }
    private val plugin = NotesPlugin()

    private fun edgeNotes(): FakeNotes =
        Robolectric.buildContentProvider(FakeNotes::class.java).create(NotesReader.AUTHORITY).get()

    private fun start(context: Context = this.context) {
        plugin.setContext(context, device)
        plugin.create()
    }

    @After
    fun stop() = plugin.destroy()

    private fun request(want: String, body: NetworkPacket.() -> Unit = {}) {
        val np = NetworkPacket("kdeconnect.remoteitup.notes.request")
        np["want"] = want
        np.body()
        assertTrue(plugin.onPacketReceived(np))
    }

    private fun answer(): NetworkPacket {
        val np = sent.poll(5, TimeUnit.SECONDS)
        assertNotNull("No answer", np)
        assertEquals("kdeconnect.remoteitup.notes", np!!.type)
        return np
    }

    private fun assertSilent() = assertNull(sent.poll(300, TimeUnit.MILLISECONDS))

    private fun assertGone() {
        val np = answer()
        assertEquals("gone", np.getString("kind"))
        assertEquals("1-100", np.getString("key"))
        assertFalse(np.hasPayload())
    }

    private fun assertListFails(why: String) {
        request("list")
        val np = answer()
        assertEquals("list", np.getString("kind"))
        assertFalse(np.getBoolean("ok", true))
        assertEquals(why, np.getString("why"))
        assertFalse(np.has("notes"))
        assertFalse(np.has("withdrawn"))
    }

    @Test
    fun listsNotesAndLeavesOutWithdrawnOnes() {
        val notes = edgeNotes()
        start()
        request("list") { this["held"] = listOf("1-100", "3-300", "../etc", "") }

        val np = answer()
        assertEquals("list", np.getString("kind"))
        assertTrue(np.getBoolean("ok"))
        val entry = np.getJsonArray("notes")!!.single().jsonObject
        assertEquals(setOf("key", "status", "revision", "audioBytes"), entry.keys)
        assertEquals("1-100", entry["key"]!!.jsonPrimitive.content)
        assertEquals("done", entry["status"]!!.jsonPrimitive.content)
        assertEquals("5", entry["audioBytes"].toString())
        assertEquals(listOf("2-200", "3-300"), np.getStringList("withdrawn"))
        assertEquals(listOf("1-100", "3-300"), notes.askedKeys)
        assertEquals(0, notes.openCursors)
        assertFalse(notes.readOnMainThread)
    }

    @Test
    fun oddHeldKeysCountAsNone() {
        val notes = edgeNotes()
        start()
        request("list") { this["held"] = "1-100" }
        assertEquals(emptyList<String>(), answer().getStringList("withdrawn"))
        assertNull(notes.askedKeys)
    }

    @Test
    fun sendsOneNote() {
        val notes = edgeNotes()
        start()
        request("note") { this["key"] = "1-100" }

        val np = answer()
        assertEquals("note", np.getString("kind"))
        assertEquals("1-100", np.getString("key"))
        assertEquals("a", np.getString("revision"))
        assertEquals("Talk", np.getString("title"))
        assertEquals(100L, np.getLong("createdAt"))
        assertEquals(900L, np.getLong("durationMs"))
        assertEquals("done", np.getString("status"))
        assertEquals("Short", np.getString("summary"))
        assertEquals("Hello", np.getJsonArray("segments")!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)

        notes.summary = null
        request("note") { this["key"] = "1-100" }
        assertFalse(answer().has("summary"))
        assertEquals(0, notes.openCursors)
    }

    @Test
    fun saysGoneWhenThereIsNothingToSend() {
        val notes = edgeNotes()
        start()
        request("note") { this["key"] = "9-900" }
        assertEquals("gone", answer().getString("kind"))

        request("audio") { this["key"] = "1-100" }
        assertGone()
        notes.audio = File.createTempFile("empty", ".wav")
        request("audio") { this["key"] = "1-100" }
        assertGone()

        notes.segments = "not json"
        request("note") { this["key"] = "1-100" }
        assertGone()
        notes.failure = SecurityException()
        request("note") { this["key"] = "1-100" }
        assertGone()
        assertEquals(0, notes.openCursors)
    }

    @Test
    fun saysGoneWithoutEdgeNotes() {
        start()
        request("note") { this["key"] = "1-100" }
        assertGone()
    }

    @Test
    fun sendsAudioWithItsSizeAndClosesIt() {
        edgeNotes().audio = File.createTempFile("note", ".wav").apply { writeText("RIFF!") }
        var content = ""
        sendAudio = { content = it.payload!!.inputStream!!.readBytes().decodeToString(); false }
        start()
        request("audio") { this["key"] = "1-100" }
        request("list")

        val np = answer()
        assertEquals("audio", np.getString("kind"))
        assertEquals("1-100", np.getString("key"))
        assertEquals(5L, np.payloadSize)
        assertEquals("list", answer().getString("kind")) // Only after the audio is done
        assertEquals("RIFF!", content)
        assertThrows(IOException::class.java) { np.payload!!.inputStream!!.read() }
    }

    @Test
    fun handlesOneRequestAtATimeAndStopsAudioWithTheLink() {
        edgeNotes().audio = File.createTempFile("note", ".wav").apply { writeText("RIFF!") }
        val finish = CountDownLatch(1)
        sendAudio = { finish.await(5, TimeUnit.SECONDS) }
        start()
        request("audio") { this["key"] = "1-100" }
        request("list")

        val audio = answer()
        assertSilent()
        assertFalse(audio.isCanceled)
        plugin.destroy()
        assertTrue(audio.isCanceled)
        finish.countDown()
        assertSilent()
    }

    @Test
    fun saysWhyThereIsNoList() {
        start()
        assertListFails("missing")
        val notes = edgeNotes()
        notes.failure = SecurityException()
        assertListFails("denied")
        notes.failure = IllegalStateException()
        assertListFails("failed")
        notes.failure = null
        notes.answersCalls = false
        request("list") { this["held"] = listOf("1-100") }
        assertEquals("failed", answer().getString("why"))
        assertEquals(0, notes.openCursors)
    }

    @Test
    fun ignoresMalformedRequests() {
        edgeNotes()
        start()
        assertFalse(plugin.onPacketReceived(NetworkPacket("kdeconnect.ping")))
        assertTrue(plugin.onPacketReceived(NetworkPacket("kdeconnect.remoteitup.notes.request")))
        request("delete") { this["key"] = "1-100" }
        for (want in listOf("note", "audio")) {
            request(want)
            request(want) { this["key"] = "../1-100" }
            request(want) { this["key"] = listOf("1-100") }
        }
        assertSilent()
    }

    @Test
    fun reportsChangesAtMostOncePerThreeSeconds() {
        start()
        val resolver = context.contentResolver
        repeat(5) { resolver.notifyChange(NotesReader.NOTES_URI, null) }
        assertEquals("changed", answer().getString("kind"))
        repeat(5) { resolver.notifyChange(NotesReader.NOTES_URI, null) }
        assertNull(sent.poll(2, TimeUnit.SECONDS))
        assertEquals("changed", answer().getString("kind"))
        assertNull(sent.poll(4, TimeUnit.SECONDS))

        plugin.destroy()
        resolver.notifyChange(NotesReader.NOTES_URI, null)
        assertSilent()
    }

    /** Android throws when Edge Notes is not there yet. The plugin still has to load and answer. */
    @Test
    fun watchesAgainAfterBeingRefused() {
        val resolver = mockk<ContentResolver>(relaxed = true) {
            every { registerContentObserver(any(), any(), any()) } throws SecurityException() andThen Unit
            every { acquireUnstableContentProviderClient(NotesReader.AUTHORITY) } returns null
        }
        start(object : ContextWrapper(context) {
            override fun getContentResolver() = resolver
        })
        repeat(2) { assertListFails("missing") }
        verify(exactly = 2) { resolver.registerContentObserver(NotesReader.NOTES_URI, true, any()) }
    }
}
