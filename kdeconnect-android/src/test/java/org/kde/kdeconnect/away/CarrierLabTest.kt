/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * This phone's carrier against the real one of the laptop, through the real relay code.
 * Started by away/lab/carriers.sh, which sets up the other parts. Skipped otherwise.
 */
class CarrierLabTest {
    private val lab = System.getenv("RIU_LAB")?.let(::File)

    private fun certificate(name: String): Certificate =
        File(lab, name).inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }

    private fun key(name: String) = KeyFactory.getInstance("EC").generatePrivate(
        PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(File(lab, name).readLines().filter { "-" !in it.take(1) }.joinToString(""))),
    )

    private inner class Phone(identity: String = "phone", laptop: String = "laptop") : Carrier.Events {
        val lines = LinkedBlockingQueue<Pair<AwayState.Line, AwayState.Problem?>>()
        val links = LinkedBlockingQueue<Pair<Mux, Mux.Stream>>()
        val goodbyes = LinkedBlockingQueue<String>()
        val announced = HashMap<Int, (Mux.Stream) -> Unit>()
        val carrier = Carrier(
            System.getenv("RIU_LAB_URL")!!,
            OkHttpClient(),
            Carrier.Pairing(key("$identity.key"), certificate("$identity.pem"), certificate("$laptop.pem"), "phone", "laptop"),
            { port, _ -> announced.remove(port) },
            this,
        )

        override fun onLine(line: AwayState.Line, problem: AwayState.Problem?) = lines.put(line to problem)
        override fun onLinked(mux: Mux, link: Mux.Stream) = links.put(mux to link)
        override fun onGoodbye(why: String) = goodbyes.put(why)

        fun link() = links.poll(20, TimeUnit.SECONDS) ?: throw AssertionError("no link, last: ${lines.toList()}")
        fun problem(): AwayState.Problem {
            while (true) (lines.poll(20, TimeUnit.SECONDS) ?: throw AssertionError("no answer")).second?.let { return it }
        }
    }

    private fun Mux.Stream.say(text: String) = output.write("$text\n".toByteArray())
    private fun Mux.Stream.hear(): String = buildString {
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) return@buildString
            append(c.toChar())
        }
    }

    private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    /** The stand-in for kdeconnectd (carriers.mjs) answers on the link. */
    @Test(timeout = 60_000)
    fun filesInBothDirectionsAndTheRules() {
        assumeTrue(lab != null)
        val phone = Phone()
        phone.carrier.start()
        val (mux, link) = phone.link()
        link.say("hello")
        assertEquals("hello back", link.hear())

        // The laptop offers a file on a port, as KDE Connect does it
        link.say("offer 3000000")
        val (port, hash) = link.hear().split(" ").let { it[1].toInt() to it[2] }
        val got = mux.dial(port, Frame.Kind.BULK).use { it.getInputStream().readBytes() }
        assertEquals(3_000_000, got.size)
        assertEquals(hash, sha(got))

        // A second time, and a port that was never offered
        for (closed in listOf(port, 9)) {
            val answer = runCatching { mux.dial(closed, Frame.Kind.BULK).use { it.getInputStream().read() } }.getOrDefault(-1)
            assertEquals(-1, answer)
        }

        // The phone offers one, and the laptop fetches it
        val data = ByteArray(3_000_000) { (it * 31 + it / 251).toByte() }
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { door ->
            phone.announced[door.localPort] = { Mux.bridge(it, Socket(InetAddress.getLoopbackAddress(), door.localPort)) }
            thread { door.accept().use { it.getOutputStream().write(data) } }
            link.say("fetch ${door.localPort}")
            assertEquals("fetched ${sha(data)}", link.hear())
        }
        // Not offered: nothing comes
        link.say("fetch 47123")
        assertEquals("fetched ${sha(ByteArray(0))}", link.hear())

        link.say("bye")
        assertEquals("sleep", phone.goodbyes.poll(10, TimeUnit.SECONDS))
        phone.carrier.stop("off")
    }

    @Test(timeout = 60_000)
    fun comesBackByItself() {
        assumeTrue(lab != null)
        val phone = Phone()
        phone.carrier.start()
        val (_, link) = phone.link()
        link.say("hello")
        assertEquals("hello back", link.hear())
        phone.carrier.networkChanged()
        val (_, next) = phone.link()
        next.say("hello")
        assertEquals("hello back", next.hear())
        assertTrue(runCatching { link.say("x"); link.hear() }.getOrDefault("").isEmpty())
        phone.carrier.stop("off")
    }

    @Test(timeout = 60_000)
    fun strangersStayOut() {
        assumeTrue(lab != null)
        // Somebody in the phone's seat without the pairing key
        val stranger = Phone(identity = "stranger")
        stranger.carrier.start()
        assertTrue(stranger.problem() in listOf(AwayState.Problem.LAPTOP_SILENT, AwayState.Problem.WRONG_DEVICE))
        assertTrue(stranger.links.isEmpty())
        stranger.carrier.stop("off")
        // A laptop that is not the paired one
        val careful = Phone(laptop = "stranger")
        careful.carrier.start()
        assertEquals(AwayState.Problem.WRONG_DEVICE, careful.problem())
        assertTrue(careful.links.isEmpty())
        careful.carrier.stop("off")
    }
}
