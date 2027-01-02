/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kde.kdeconnect.away.AwayState.Check
import org.kde.kdeconnect.away.AwayState.Laptop
import org.kde.kdeconnect.away.AwayState.Line
import org.kde.kdeconnect.away.AwayState.Place
import org.kde.kdeconnect.away.AwayState.Problem
import org.kde.kdeconnect.away.AwayState.Setup
import org.kde.kdeconnect_tp.R
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class AwayTextTest {
    private val zone = ZoneOffset.UTC
    private val nowMs = Instant.parse("2027-01-02T15:00:00Z").toEpochMilli()
    private val earlierTodayMs = Instant.parse("2027-01-02T14:05:00Z").toEpochMilli()
    private val yesterdayMs = Instant.parse("2027-01-01T21:30:00Z").toEpochMilli()

    private val stringsById: Map<Int, String> by lazy { loadAwayStrings() }

    private fun UiText.render(): String {
        val template = stringsById[resId]
            ?: error("Missing string in strings_away.xml for resource id $resId")
        val unescaped = template.replace("\\'", "'")
        return if (args.isEmpty()) {
            unescaped.replace("%%", "%")
        } else {
            String.format(Locale.US, unescaped, *args.toTypedArray())
        }
    }

    @Test
    fun everyProblemGivesHeadlineAndHelpfulText() {
        for (problem in Problem.entries) {
            val state = AwayState(
                laptopName = "rog",
                setup = Setup.READY,
                place = Place.AWAY,
                line = Line.IDLE,
                problem = problem,
                lastSeen = earlierTodayMs,
            )
            val headline = awayHeadline(state).render()
            val body = awayProblemText(state)?.render()

            assertTrue("Missing headline for $problem", headline.isNotBlank())
            assertNotNull("Missing problem text for $problem", body)
            assertTrue("Blank problem text for $problem", body!!.isNotBlank())
            assertNotEquals("Error", headline)
            assertNotEquals("Error", body)
            if (problem != Problem.FINGERPRINT_FAILED) {
                assertFalse("Unexpected 'try again' for $problem: $body", body.contains("try again", ignoreCase = true))
            }
        }
    }

    @Test
    fun laptopGoodbyesExplainWhatHappenedAndSinceWhen() {
        for (why in listOf("sleep", "shutdown", "battery", "off", "near", "custom")) {
            val state = AwayState(
                laptopName = "rog",
                setup = Setup.READY,
                place = Place.AWAY,
                line = Line.IDLE,
                problem = Problem.LAPTOP_SILENT,
                goodbye = why,
                lastSeen = earlierTodayMs,
            )
            val headline = awayHeadline(state).render()
            val problem = awayProblemText(state)?.render()
            val detail = awayDetail(state, nowMs, zone).joinToString(" · ") { it.render() }

            assertTrue(headline.isNotBlank())
            assertTrue(problem != null && problem.isNotBlank())
            assertTrue("Expected timestamp in detail for $why, got: $detail", detail.contains("14:05"))
        }

        val cleanSleep = AwayState(
            laptopName = "rog",
            setup = Setup.READY,
            place = Place.AWAY,
            line = Line.IDLE,
            goodbye = "sleep",
            lastSeen = earlierTodayMs,
        )
        assertTrue(awayHeadline(cleanSleep).render().contains("asleep"))
        assertTrue(awayProblemText(cleanSleep)!!.render().contains("cannot wake"))
    }

    @Test
    fun everyCheckIdGivesLabelAndActionText() {
        for (id in Check.Id.entries) {
            val okText = awayCheckText(Check(id, ok = true)).render()
            val pendingText = awayCheckText(Check(id, ok = null)).render()
            val warnText = awayCheckText(Check(id, ok = false)).render()

            assertTrue("Blank ok text for $id", okText.isNotBlank())
            assertTrue("Blank pending text for $id", pendingText.isNotBlank())
            assertTrue("Blank warning text for $id", warnText.isNotBlank())
            assertEquals(okText, pendingText)
            assertNotEquals("Warning text should guide the user for $id", okText, warnText)
        }
    }

    @Test
    fun everyLineAndSetupAndPlaceGivesHeadlineAndDetail() {
        for (setup in Setup.entries) {
            val state = AwayState("rog", setup = setup, place = Place.DESK)
            assertTrue(awayHeadline(state).render().isNotBlank())
            val detail = awayDetail(state, nowMs, zone)
            assertTrue(detail.isNotEmpty())
            detail.forEach { assertTrue(it.render().isNotBlank()) }
        }

        for (place in Place.entries) {
            val idleState = AwayState("rog", setup = Setup.READY, place = place, line = Line.IDLE)
            assertTrue(awayHeadline(idleState).render().isNotBlank())
            assertTrue(awayDetail(idleState, nowMs, zone).isNotEmpty())
        }

        assertEquals("At your desk", awayPlaceText(Place.DESK).render())
        assertEquals("Same Wi-Fi", awayPlaceText(Place.SAME_NETWORK).render())
        assertEquals("Away, through Cloudflare", awayPlaceText(Place.AWAY).render())

        for (line in Line.entries) {
            val state = AwayState(
                laptopName = "rog",
                setup = Setup.READY,
                place = Place.AWAY,
                line = line,
                delayMs = if (line == Line.CONNECTED) 42 else null,
                bytes = if (line == Line.CONNECTED) 2_500_000L else 0L,
                lastSeen = earlierTodayMs,
            )
            assertTrue("Blank headline for $line", awayHeadline(state).render().isNotBlank())
            val detail = awayDetail(state, nowMs, zone).joinToString(" · ") { it.render() }
            assertTrue("Blank detail for $line", detail.isNotBlank())
            if (line == Line.CONNECTED) {
                assertTrue(detail.contains("42 ms"))
                assertTrue(detail.contains("2.5 MB"))
            }
        }

        val openState = AwayState("rog", setup = Setup.READY, place = Place.AWAY, line = Line.CONNECTED, open = true)
        val lockedState = openState.copy(open = false)
        assertNotEquals(awayHeadline(openState), awayHeadline(lockedState))
    }

    @Test
    fun mainButtonMatchesEachState() {
        assertEquals(MainButton.SET_UP, awayMainButton(AwayState("rog", setup = Setup.NONE)))
        assertNull(awayMainButton(AwayState("rog", setup = Setup.WAITING_FOR_CERTIFICATE)))

        assertEquals(MainButton.CONNECT, awayMainButton(AwayState("rog", setup = Setup.READY, line = Line.IDLE)))
        assertEquals(
            MainButton.CONNECT,
            awayMainButton(AwayState("rog", setup = Setup.READY, line = Line.IDLE, problem = Problem.DAILY_LIMIT)),
        )
        assertEquals(
            MainButton.SET_UP,
            awayMainButton(AwayState("rog", setup = Setup.READY, line = Line.IDLE, problem = Problem.NOT_ALLOWED)),
        )
        assertEquals(
            MainButton.SET_UP,
            awayMainButton(AwayState("rog", setup = Setup.READY, line = Line.IDLE, problem = Problem.KEY_LOST)),
        )

        assertEquals(MainButton.HANG_UP, awayMainButton(AwayState("rog", setup = Setup.READY, line = Line.CONNECTING)))
        assertEquals(MainButton.HANG_UP, awayMainButton(AwayState("rog", setup = Setup.READY, line = Line.WAITING_FOR_LAPTOP)))

        assertEquals(
            MainButton.USE_FINGERPRINT,
            awayMainButton(AwayState("rog", setup = Setup.READY, line = Line.CONNECTED, open = false)),
        )
        assertEquals(
            MainButton.HANG_UP,
            awayMainButton(AwayState("rog", setup = Setup.READY, line = Line.CONNECTED, open = true)),
        )
    }

    @Test
    fun laptopAndTimeFormattingWork() {
        val laptop = Laptop(battery = 62, charging = false, locked = true, lidClosed = true)
        assertTrue(awayLaptopPowerText(laptop).render().contains("62%"))
        assertTrue(awayLaptopLockText(laptop).render().contains("locked"))
        assertTrue(awayLaptopLidText(laptop).render().contains("closed"))
        assertEquals("As of 14:05", awayLaptopAsOfText(earlierTodayMs, nowMs, zone).render())
        assertEquals("1 Jan, 21:30", formatWhen(yesterdayMs, nowMs, zone))
    }

    private fun loadAwayStrings(): Map<Int, String> {
        val file = listOf(
            File("src/main/res/values/strings_away.xml"),
            File("kdeconnect-android/src/main/res/values/strings_away.xml"),
        ).firstOrNull(File::exists) ?: error("strings_away.xml not found from ${File(".").absolutePath}")

        val idsByName = R.string::class.java.fields.associate { it.name to it.getInt(null) }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = mutableMapOf<Int, String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i)
            val name = el.attributes.getNamedItem("name").nodeValue
            val id = idsByName[name] ?: error("No R.string field for $name")
            map[id] = el.textContent
        }
        return map
    }
}
