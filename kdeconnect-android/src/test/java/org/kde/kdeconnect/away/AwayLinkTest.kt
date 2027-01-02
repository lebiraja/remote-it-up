/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import android.content.Context
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.DeviceInfo
import org.kde.kdeconnect.DeviceType
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.backends.BaseLink
import org.kde.kdeconnect.backends.BaseLinkProvider
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.Socket
import java.security.cert.Certificate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The test plays the laptop, also one that lies. */
class AwayLinkTest {
    private val toPhone = PipedOutputStream()
    private val fromPhone = PipedInputStream(1 shl 20)
    private val certificate = mockk<Certificate>()
    private val provider = AwayLinkProvider(manager = null)
    private val said = LinkedBlockingQueue<String>()
    private val arrived = LinkedBlockingQueue<String>()
    private val appeared = LinkedBlockingQueue<BaseLink>()
    private val lost = LinkedBlockingQueue<BaseLink>()
    private val dialed = LinkedBlockingQueue<Int>()
    private lateinit var link: AwayLink
    private lateinit var runner: Thread
    private var refused = 0

    private val wire = object : AwayLink.Wire {
        override val input = PipedInputStream(toPhone, 1 shl 20)
        override val output = PipedOutputStream(fromPhone)
        override fun dial(port: Int): Socket {
            dialed.add(port)
            throw IOException("not in this test")
        }
        override fun announce(port: Int, ms: Long) = Unit
        override fun close() {
            output.close()
            toPhone.close()
        }
    }

    private val callback = object : Device.SendPacketStatusCallback() {
        override fun onSuccess() = Unit
        override fun onFailure(e: Throwable) = Unit
    }

    private fun identity(id: String) = DeviceInfo(id, certificate, "x", DeviceType.LAPTOP, 8, setOf("a"), setOf("b")).toIdentityPacket()

    @Before
    fun start() {
        provider.addConnectionReceiver(object : BaseLinkProvider.ConnectionReceiver {
            override fun onConnectionReceived(link: BaseLink) {
                link.addPacketReceiver { arrived.add(it.type) }
                appeared.add(link)
            }
            override fun onDeviceInfoUpdated(deviceInfo: DeviceInfo) = Unit
            override fun onConnectionLost(link: BaseLink) {
                lost.add(link)
            }
        })
        link = AwayLink(mockk<Context>(), provider, wire, identity(PHONE), LAPTOP, certificate, { refused++ }) { _, np -> said.add(np.getString("state")) }
        runner = thread { link.run() }
        assertEquals("kdeconnect.identity", heard().type)
    }

    @After
    fun stop() {
        wire.close()
        runner.join(5000)
        assertFalse(runner.isAlive)
    }

    private fun tell(np: NetworkPacket) {
        toPhone.write(np.serialize().toByteArray())
        toPhone.flush()
    }

    private fun tell(type: String, vararg body: Pair<String, String>) = tell(NetworkPacket(type).also { body.forEach { (k, v) -> it[k] = v } })
    private fun heard() = NetworkPacket.unserialize(AwayLink.readLine(fromPhone)!!)
    private fun send(type: String, change: NetworkPacket.() -> Unit = {}) = link.sendPacket(NetworkPacket(type).apply(change), callback, true)
    private fun <T> LinkedBlockingQueue<T>.next(): T? = poll(5, TimeUnit.SECONDS)

    private fun open() {
        tell(identity(LAPTOP))
        tell(AwayLink.PACKET_TYPE_AWAY, "state" to "open")
        assertEquals("open", said.next())
        assertEquals(link, appeared.next())
    }

    @Test
    fun nothingPassesBeforeTheLaptopOpens() {
        tell(identity(LAPTOP))
        tell("kdeconnect.ping")
        tell(AwayLink.PACKET_TYPE_AWAY, "state" to "locked")
        assertEquals("locked", said.next())
        assertTrue(appeared.isEmpty())
        assertTrue(arrived.isEmpty())
        assertFalse(send("kdeconnect.ping"))
        assertEquals(0, fromPhone.available())
    }

    @Test
    fun anotherDeviceIsLeft() {
        tell(identity("b".repeat(32)))
        runner.join(5000)
        assertFalse(runner.isAlive)
        assertTrue(appeared.isEmpty())
    }

    @Test
    fun onlyWhatTheRulesAllowPassesAfterwards() {
        open()
        tell("kdeconnect.pair")
        tell("kdeconnect.clipboard", "content" to "x")
        tell("kdeconnect.sms.request")
        tell("kdeconnect.runcommand")
        tell("kdeconnect.battery")
        assertEquals("kdeconnect.battery", arrived.next())
        assertTrue(arrived.isEmpty())

        assertFalse(send("kdeconnect.pair"))
        assertFalse(send("kdeconnect.runcommand.request") { this["requestCommandList"] = true })
        assertEquals("sent by itself", 0, refused)
        assertFalse(send("kdeconnect.runcommand.request") { this["key"] = "x" })
        assertEquals(1, refused)
        assertTrue(send("kdeconnect.ping"))
        assertEquals("kdeconnect.ping", heard().type)
    }

    @Test
    fun aFileThatMayNotArriveIsNotFetched() {
        open()
        val np = NetworkPacket("kdeconnect.share.request")
        np.payloadTransferInfo = kotlinx.serialization.json.buildJsonObject { put("port", kotlinx.serialization.json.JsonPrimitive(1739)) }
        tell(np)
        tell("kdeconnect.ping")
        assertEquals("kdeconnect.ping", arrived.next())
        assertTrue(dialed.isEmpty())
    }

    @Test
    fun theDeviceLosesTheLinkWhenTheWireEnds() {
        open()
        toPhone.close()
        assertEquals(link, lost.next())
    }

    /** Must match AwayLinkTest::rulesAfterOpening on the laptop. */
    @Test
    fun rulesThatLookInside() {
        fun leaves(type: String, change: NetworkPacket.() -> Unit) = AwayRules.mayLeave(NetworkPacket(type).apply(change))
        val share = "kdeconnect.share.request"
        assertTrue(leaves(share) { this["filename"] = "a" })
        assertTrue(leaves(share) { this["text"] = "a" })
        assertFalse(leaves(share) { this["url"] = "https://example.com" })
        assertFalse(leaves(share) { this["filename"] = "a"; this["open"] = true })
        val power = "kdeconnect.remoteitup.power.request"
        assertTrue(leaves(power) { this["action"] = "lock" })
        for (action in listOf("sleep", "restart", "shutdown", "")) assertFalse(action, leaves(power) { this["action"] = action })
        assertFalse(leaves("kdeconnect.something.new") { })
        val notes = NetworkPacket("kdeconnect.remoteitup.notes.request")
        assertTrue(AwayRules.mayArrive(notes))
        assertFalse(AwayRules.mayArrive(notes.also { it["want"] = "audio" }))
    }

    private companion object {
        val PHONE = "a".repeat(32)
        val LAPTOP = "c".repeat(32)
    }
}
