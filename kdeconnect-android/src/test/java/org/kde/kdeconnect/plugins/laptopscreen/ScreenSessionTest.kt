/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kde.kdeconnect.plugins.laptopscreen.ScreenSession.State

class ScreenSessionTest {
    private class Line(val door: ScreenSession.Door, val events: ScreenSession.Events) : ScreenSession.Connection, LaptopInput by FakeLaptop() {
        var closed = false
        var watched = true
        override fun watch(on: Boolean) { watched = on }
        override fun close() { closed = true }
    }

    private val time = FakeTime()
    private val sent = mutableListOf<Map<String, String>>()
    private val lines = mutableListOf<Line>()
    private var wifi = true
    private var signature: String? = "SIG"
    private var signed = byteArrayOf()
    private val session = ScreenSession(
        object : ScreenSession.Laptop {
            override fun send(vararg body: Pair<String, String>) { sent += body.toMap() }
            override fun sign(challenge: ByteArray) = signature.also { signed = challenge }
            override fun connect(door: ScreenSession.Door, events: ScreenSession.Events) =
                if (wifi) Line(door, events).also { lines += it } else null
        },
        time::after,
    )
    private val why get() = (session.state.value as State.Ended).why

    private fun packet(state: String, vararg fields: Pair<String, String>) = session.onPacket(state) { fields.toMap()[it].orEmpty() }
    private fun open(password: String = "p") =
        packet("open", "session" to "s", "port" to "1730", "user" to "u", "password" to password, "fingerprint" to "f")
    private fun actions() = sent.map { it["action"] }.also { sent.clear() }

    private fun signIn() {
        session.start("KEY")
        packet("challenge", "challenge" to "AAEC")
    }

    private fun goLive(): Line {
        signIn()
        open()
        lines.last().events.onPicture()
        sent.clear()
        return lines.last()
    }

    @Test
    fun fromStartToEnd() {
        session.start("KEY")
        assertEquals(mapOf("action" to "start", "key" to "KEY"), sent.last())
        packet("challenge", "challenge" to "AAEC")
        assertTrue(signed.contentEquals(byteArrayOf(0, 1, 2)))
        assertEquals(mapOf("action" to "sign", "signature" to "SIG"), sent.last())
        packet("question")
        assertEquals(State.Question, session.state.value)
        open()
        assertEquals(1730, lines.single().door.port)
        assertEquals(State.Connecting, session.state.value)
        lines.single().events.onPicture()
        assertEquals(State.Live, session.state.value)
        time.pass(3_600_000)
        assertEquals(State.Live, session.state.value) // no time limit once it runs
        session.stop()
        assertEquals("stop", sent.last()["action"])
        assertTrue(lines.single().closed)
        assertEquals(Ending.CLOSED, why)
    }

    @Test
    fun nothingOpensWithoutASignature() {
        open() // out of nowhere
        assertTrue(session.isOver)
        session.start("KEY")
        open()
        packet("question")
        assertEquals(State.Asking, session.state.value)
        signature = null // the phone is locked, or the key is gone
        packet("challenge", "challenge" to "AAEC")
        assertEquals(Ending.BAD_SIGNATURE, why)
        open()
        assertTrue(lines.isEmpty())
        assertEquals(listOf("start", "stop"), actions())
    }

    @Test
    fun everyStepHasALimit() {
        session.start("KEY")
        time.pass(10_000)
        assertEquals(Ending.NO_ANSWER, why)

        signIn()
        packet("question")
        time.pass(66_000)
        assertEquals(Ending.DECLINED, why)

        signIn()
        time.pass(13_000)
        assertEquals(Ending.NO_ANSWER, why)

        signIn()
        open()
        time.pass(11_000)
        assertEquals(Ending.NO_PICTURE, why)
        assertTrue(lines.last().closed)
        assertEquals("stop", sent.last()["action"])
    }

    @Test
    fun saysWhatTheLaptopSaid() {
        Ending.entries.forEach {
            signIn()
            packet("ended", "reason" to it.code)
            assertEquals(it, why)
        }
        session.start("KEY")
        packet("ended", "reason" to "something new")
        assertEquals(Ending.SERVER_FAILED, why)
        assertFalse("stop" in actions()) // it knows
    }

    @Test
    fun aLateAnswerToTheLastStopDoesNotEndTheNextTry() {
        signIn()
        session.stop()
        session.start("KEY")
        packet("ended", "reason" to "stopped")
        assertEquals(State.Asking, session.state.value)
    }

    @Test
    fun comesBackAfterALoss() {
        val first = goLive()
        first.events.onEnd(Ending.LOST)
        assertEquals(State.Returning, session.state.value)
        assertTrue(first.closed)
        time.pass(0)
        assertEquals(mapOf("action" to "reconnect", "session" to "s"), sent.last())
        time.pass(4_000)
        assertEquals(3, actions().size) // the request may get lost too
        open()
        assertEquals(State.Returning, session.state.value) // the last picture stays
        lines.last().events.onPicture()
        assertEquals(State.Live, session.state.value)
        time.pass(60_000)
        assertEquals(State.Live, session.state.value)
        assertEquals(emptyList<String>(), actions())
    }

    @Test
    fun givesUpWhenTheLaptopIsGone() {
        goLive().events.onEnd(Ending.LOST)
        time.pass(21_000)
        assertEquals(Ending.LOST, why)

        // It lets us in each time and drops us each time
        goLive()
        repeat(5) {
            lines.last().events.onEnd(Ending.LOST)
            open()
        }
        lines.last().events.onEnd(Ending.LOST)
        assertEquals(Ending.LOST, why)
    }

    @Test
    fun anOldConnectionCannotEndTheNewOne() {
        val old = goLive()
        open("new") // the laptop started its server again
        assertTrue(old.closed)
        old.events.onEnd(Ending.LOST)
        old.events.onPicture()
        assertEquals(State.Connecting, session.state.value)
        lines.last().events.onPicture()
        assertEquals(State.Live, session.state.value)
    }

    @Test
    fun neverComesBackToAnotherLaptop() {
        signIn()
        open()
        lines.last().events.onEnd(Ending.WRONG_LAPTOP)
        assertEquals(Ending.WRONG_LAPTOP, why)
        time.pass(30_000)
        assertFalse("reconnect" in actions())
        assertEquals(1, lines.size)
    }

    @Test
    fun aMinuteInTheBackgroundEndsIt() {
        val line = goLive()
        session.background()
        assertFalse(line.watched)
        time.pass(50_000)
        session.foreground()
        assertTrue(line.watched)
        time.pass(50_000)
        assertEquals(State.Live, session.state.value)
        session.background()
        time.pass(61_000)
        assertEquals(Ending.CLOSED, why)
        assertTrue(line.closed)
    }

    @Test
    fun leavingBeforeThePictureStopsItToo() {
        signIn()
        session.background()
        open()
        assertFalse(lines.last().watched)
        session.foreground()
        assertTrue(lines.last().watched)
    }

    @Test
    fun unlocksAndGoesOn() {
        session.start("KEY")
        packet("ended", "reason" to "locked")
        sent.clear()
        session.unlock()
        assertEquals(State.Unlocking, session.state.value)
        packet("unlocked")
        assertEquals(State.Asking, session.state.value)
        assertEquals(listOf("unlock", "start"), actions())

        packet("ended", "reason" to "busy")
        session.unlock() // only helps when it is locked
        assertEquals(Ending.BUSY, why)
    }

    @Test
    fun saysSoWithoutWifi() {
        wifi = false
        signIn()
        open()
        assertEquals(Ending.NO_WIFI, why)
    }
}
