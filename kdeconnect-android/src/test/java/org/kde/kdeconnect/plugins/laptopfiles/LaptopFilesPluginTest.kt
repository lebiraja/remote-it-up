/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopfiles

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.NetworkPacket
import java.io.ByteArrayInputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class LaptopFilesPluginTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val sent = LinkedBlockingQueue<NetworkPacket>()
    private val device = mockk<Device>(relaxed = true) {
        every { deviceId } returns "laptop"
        every { name } returns "My Laptop"
        every { nameFlow } returns MutableStateFlow("My Laptop")
        every { isReachableFlow } returns MutableStateFlow(true)
        every { isReachable } returns true
        every { sendPacket(any()) } answers { sent += arg<NetworkPacket>(0) }
    }
    private val savedFiles = mutableListOf<Pair<String, ByteArray>>()
    private var fakeFreeSpace = 100_000_000L

    private val plugin = LaptopFilesPlugin().apply {
        freeSpaceBytes = { fakeFreeSpace }
        saveToDownloads = { partFile, fileName ->
            savedFiles += fileName to partFile.readBytes()
            partFile.delete()
            Uri.parse("content://downloads/public_downloads/${savedFiles.size}")
        }
    }

    private fun start() {
        plugin.setContext(context, device)
        plugin.create()
    }

    @After
    fun tearDown() {
        plugin.destroy()
        plugin.onDeviceUnpaired(context, "laptop")
    }

    private fun nextRequest(): NetworkPacket {
        val np = sent.poll(5, TimeUnit.SECONDS)
        assertNotNull("Expected outgoing request packet", np)
        assertEquals(LaptopFilesPlugin.PACKET_TYPE_FILES_REQUEST, np!!.type)
        return np
    }

    private fun assertSilent() = assertNull(sent.poll(200, TimeUnit.MILLISECONDS))

    private fun deliver(state: String, payload: ByteArray? = null, fill: NetworkPacket.() -> Unit = {}) {
        val np = NetworkPacket(LaptopFilesPlugin.PACKET_TYPE_FILES)
        np["state"] = state
        np.fill()
        if (payload != null) {
            np.payload = NetworkPacket.Payload(ByteArrayInputStream(payload), payload.size.toLong())
        }
        assertTrue(plugin.onPacketReceived(np))
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun awaitCondition(timeoutMs: Long = 5000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20)
        }
        assertTrue("Condition timed out", predicate())
    }

    @Test
    fun keepsAliveAndIgnoresOtherPacketTypes() {
        assertTrue(plugin.keepAliveWhenUnreachable)
        assertEquals(listOf(LaptopFilesPlugin.PACKET_TYPE_FILES), plugin.supportedPacketTypes.toList())
        assertEquals(listOf(LaptopFilesPlugin.PACKET_TYPE_FILES_REQUEST), plugin.outgoingPacketTypes.toList())

        start()
        assertFalse(plugin.onPacketReceived(NetworkPacket("kdeconnect.ping")))
    }

    @Test
    fun requestsRootsListsFoldersAndNavigatesUp() {
        start()
        plugin.openRoots()
        assertEquals("roots", nextRequest().getString("action"))

        deliver("roots") {
            this["roots"] = JsonArray(
                listOf(
                    JsonObject(mapOf("id" to JsonPrimitive("downloads"), "name" to JsonPrimitive("Downloads"))),
                ),
            )
        }
        val roots = plugin.browseState.value as LaptopFilesPlugin.BrowseState.Roots
        assertEquals(listOf(LaptopFilesPlugin.RootItem("downloads", "Downloads")), roots.roots)

        val root = roots.roots.single()
        plugin.openFolder(root, "work")
        val listReq = nextRequest()
        assertEquals("list", listReq.getString("action"))
        assertEquals("downloads", listReq.getString("root"))
        assertEquals("work", listReq.getString("path"))

        deliver("list") {
            this["root"] = "downloads"
            this["path"] = "work"
            this["more"] = true
            this["entries"] = JsonArray(
                listOf(
                    JsonObject(
                        mapOf(
                            "name" to JsonPrimitive("sub"),
                            "folder" to JsonPrimitive(true),
                            "size" to JsonPrimitive(0),
                            "modified" to JsonPrimitive(1000L),
                        ),
                    ),
                    JsonObject(
                        mapOf(
                            "name" to JsonPrimitive("notes.txt"),
                            "folder" to JsonPrimitive(false),
                            "size" to JsonPrimitive(42L),
                            "modified" to JsonPrimitive(2000L),
                        ),
                    ),
                ),
            )
        }

        val folder = plugin.browseState.value as LaptopFilesPlugin.BrowseState.Folder
        assertEquals("work", folder.path)
        assertTrue(folder.more)
        assertEquals(2, folder.entries.size)
        assertTrue(folder.entries[0].folder)
        assertEquals("notes.txt", folder.entries[1].name)

        assertTrue(plugin.goUp())
        val upReq = nextRequest()
        assertEquals("list", upReq.getString("action"))
        assertEquals("", upReq.getString("path"))

        assertTrue(plugin.goUp())
        assertEquals("roots", nextRequest().getString("action"))
        assertFalse(plugin.goUp())
    }

    @Test
    fun queuesTransfersOneAtATimeAndSanitizesName() {
        start()
        val firstBytes = "first-file".encodeToByteArray()
        val secondBytes = "second".encodeToByteArray()

        val id1 = plugin.enqueue("downloads", "dir/sub/bad:name?.txt", firstBytes.size.toLong(), 100L)
        val id2 = plugin.enqueue("downloads", "two.bin", secondBytes.size.toLong(), 200L)

        val req1 = nextRequest()
        assertEquals("get", req1.getString("action"))
        assertEquals(id1, req1.getString("transfer"))
        assertEquals(0L, req1.getLong("offset"))
        assertFalse(req1.has("size"))
        assertSilent() // Second waits in queue until first is done.

        deliver("file", firstBytes) {
            this["transfer"] = id1
            this["size"] = firstBytes.size.toLong()
            this["modified"] = 100L
            this["offset"] = 0L
        }
        deliver("done") {
            this["transfer"] = id1
            this["sha256"] = sha256(firstBytes)
        }

        val req2 = nextRequest()
        assertEquals("get", req2.getString("action"))
        assertEquals(id2, req2.getString("transfer"))

        deliver("file", secondBytes) {
            this["transfer"] = id2
            this["size"] = secondBytes.size.toLong()
            this["modified"] = 200L
            this["offset"] = 0L
        }
        deliver("done") {
            this["transfer"] = id2
            this["sha256"] = sha256(secondBytes)
        }

        awaitCondition { savedFiles.size == 2 }
        assertEquals("bad_name_.txt", savedFiles[0].first)
        assertEquals("first-file", savedFiles[0].second.decodeToString())
        assertEquals("two.bin", savedFiles[1].first)
        assertEquals("second", savedFiles[1].second.decodeToString())
    }

    @Test
    fun resumesWaitingTransferWhenOnCreateRunsAgain() {
        start()
        val full = "hello-remote-world".encodeToByteArray()
        val id = plugin.enqueue("downloads", "msg.txt", full.size.toLong(), 555L)

        val req1 = nextRequest()
        assertEquals(0L, req1.getLong("offset"))

        // Deliver only first 6 bytes, then drop the link.
        deliver("file", full.copyOfRange(0, 6)) {
            this["transfer"] = id
            this["size"] = full.size.toLong()
            this["modified"] = 555L
            this["offset"] = 0L
        }
        awaitCondition { plugin.transferState.value?.state is Fetch.State.Waiting }
        plugin.destroy()

        // Laptop comes back: onCreate runs again on the same kept-alive plugin instance.
        plugin.create()
        val req2 = nextRequest()
        assertEquals("get", req2.getString("action"))
        assertEquals(id, req2.getString("transfer"))
        assertEquals(6L, req2.getLong("offset"))
        assertEquals(full.size.toLong(), req2.getLong("size"))
        assertEquals(555L, req2.getLong("modified"))

        deliver("file", full.copyOfRange(6, full.size)) {
            this["transfer"] = id
            this["size"] = full.size.toLong()
            this["modified"] = 555L
            this["offset"] = 6L
        }
        deliver("done") {
            this["transfer"] = id
            this["sha256"] = sha256(full)
        }

        awaitCondition { savedFiles.size == 1 }
        assertEquals("msg.txt", savedFiles.single().first)
        assertEquals("hello-remote-world", savedFiles.single().second.decodeToString())
    }

    @Test
    fun changedErrorRestartsFromZeroAndCancelStopsTransfer() {
        start()
        val id = plugin.enqueue("downloads", "changing.bin", 10L, 100L)
        assertEquals(0L, nextRequest().getLong("offset"))

        deliver("file", "1234".encodeToByteArray()) {
            this["transfer"] = id
            this["size"] = 10L
            this["modified"] = 100L
            this["offset"] = 0L
        }
        awaitCondition { plugin.transferState.value?.state is Fetch.State.Waiting }

        deliver("error") {
            this["transfer"] = id
            this["reason"] = Fetch.REASON_CHANGED
        }
        val restartReq = nextRequest()
        assertEquals("get", restartReq.getString("action"))
        assertEquals(0L, restartReq.getLong("offset"))
        assertFalse(restartReq.has("size"))

        plugin.cancelTransfer(id)
        val cancelReq = nextRequest()
        assertEquals("cancel", cancelReq.getString("action"))
        assertEquals(id, cancelReq.getString("transfer"))
    }

    @Test
    fun checksFreeSpaceBeforeStartingTransfer() {
        fakeFreeSpace = 50L
        start()
        plugin.enqueue("downloads", "big.iso", 1024L, 100L)

        awaitCondition { plugin.transferState.value?.state is Fetch.State.Failed }
        assertEquals(
            Fetch.State.Failed(Fetch.REASON_NO_SPACE),
            plugin.transferState.value?.state,
        )
        assertSilent()
    }

    @Test
    fun surfacesBrowseAndTransferErrors() {
        start()
        val root = LaptopFilesPlugin.RootItem("downloads", "Downloads")
        plugin.openFolder(root, "secret")
        nextRequest()

        deliver("error") {
            this["root"] = "downloads"
            this["path"] = "secret"
            this["reason"] = Fetch.REASON_NOT_ALLOWED
        }
        val browseError = plugin.browseState.value as LaptopFilesPlugin.BrowseState.Error
        assertEquals(Fetch.REASON_NOT_ALLOWED, browseError.reason)

        val id = plugin.enqueue("downloads", "missing.txt", 10L, 100L)
        nextRequest()
        deliver("error") {
            this["transfer"] = id
            this["reason"] = Fetch.REASON_NOT_FOUND
        }
        awaitCondition { plugin.transferState.value?.state is Fetch.State.Failed }
        assertEquals(Fetch.State.Failed(Fetch.REASON_NOT_FOUND), plugin.transferState.value?.state)
    }

    @Test
    fun browseTimesOutAfterLimit() {
        plugin.browseTimeoutMs = 50L
        start()
        plugin.openRoots()
        nextRequest()

        awaitCondition { plugin.browseState.value is LaptopFilesPlugin.BrowseState.Error }
        assertEquals(
            Fetch.REASON_TIMEOUT,
            (plugin.browseState.value as LaptopFilesPlugin.BrowseState.Error).reason,
        )
    }

    private fun deliverPart(id: String, part: ByteArray, size: Long, offset: Long = 0) = deliver("file", part) {
        this["transfer"] = id
        this["size"] = size
        this["modified"] = 100L
        this["offset"] = offset
    }

    @Test
    fun cancelDoesNotWaitForTheFile() {
        start()
        val id = plugin.enqueue("downloads", "long.bin", 10L, 100L)
        nextRequest()
        val toPhone = PipedOutputStream()
        val np = NetworkPacket(LaptopFilesPlugin.PACKET_TYPE_FILES)
        np["state"] = "file"
        np["transfer"] = id
        np["size"] = 10L
        np["modified"] = 100L
        np["offset"] = 0L
        np.payload = NetworkPacket.Payload(PipedInputStream(toPhone), 10L)
        toPhone.write("1234".encodeToByteArray())
        plugin.onPacketReceived(np)
        awaitCondition { plugin.transferState.value?.done == 4L }

        plugin.cancelTransfer(id)
        assertEquals("cancel", nextRequest().getString("action"))
        awaitCondition { plugin.transferState.value == null }
    }

    @Test
    fun aFileThatNeverStopsChangingIsGivenUp() {
        plugin.resumeRetryDelayMs = 1
        start()
        val id = plugin.enqueue("downloads", "growing.log", 4L, 100L)
        repeat(3) {
            assertEquals(0L, nextRequest().getLong("offset"))
            deliverPart(id, "1234".encodeToByteArray(), 4L)
            deliver("error") {
                this["transfer"] = id
                this["reason"] = Fetch.REASON_CHANGED
            }
        }
        awaitCondition { plugin.transferState.value?.state is Fetch.State.Failed }
        assertEquals(Fetch.State.Failed(Fetch.REASON_CHANGED), plugin.transferState.value?.state)
        assertSilent()
    }

    @Test
    fun aBrokenConnectionGoesOnWhereItStopped() {
        plugin.resumeRetryDelayMs = 1
        start()
        val id = plugin.enqueue("downloads", "a.bin", 10L, 100L)
        nextRequest()
        deliverPart(id, "1234".encodeToByteArray(), 10L)
        // What the laptop says if only the file's own connection broke
        deliver("error") {
            this["transfer"] = id
            this["reason"] = Fetch.REASON_UNREADABLE
        }
        val again = nextRequest()
        assertEquals(4L, again.getLong("offset"))
        assertEquals(100L, again.getLong("modified"))

        // Without any progress it ends, and a retry by hand still goes on from there
        repeat(4) {
            deliverPart(id, ByteArray(0), 10L, offset = 4L)
            if (it < 3) assertEquals(4L, nextRequest().getLong("offset"))
        }
        deliver("error") {
            this["transfer"] = id
            this["reason"] = Fetch.REASON_UNREADABLE
        }
        awaitCondition { plugin.transferState.value?.state is Fetch.State.Failed }
        plugin.retryLastFailed()
        val byHand = nextRequest()
        assertEquals(4L, byHand.getLong("offset"))
        assertEquals(100L, byHand.getLong("modified"))
    }
}
