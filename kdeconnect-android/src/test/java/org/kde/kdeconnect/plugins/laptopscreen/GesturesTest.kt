/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GesturesTest {
    private val laptop = FakeLaptop()
    private val time = FakeTime()

    /** A phone held sideways: the picture is 1600 of its 2400 pixels wide, at half size. */
    private val view = Viewport().apply {
        setView(2400, 1000, 0)
        setPicture(3200, 2000)
    }
    private val touch = TouchGestures(view, laptop, 1f, time::after)
    private val pointer = PointerGestures(view, laptop, 1f, time::after).apply { centre() }

    private fun at(vararg places: Pair<Int, Int>) = places.mapIndexed { i, (x, y) -> Finger(i, x.toFloat(), y.toFloat()) }

    private fun Gestures.tap(vararg places: Pair<Int, Int>) {
        places.indices.forEach { down(at(*places).take(it + 1), it, time.now) }
        time.pass(50)
        places.indices.reversed().forEach { up(at(*places).take(it + 1), it, time.now) }
    }

    @Test
    fun fitsAndCentresThePicture() {
        assertEquals(0.5f, view.scale)
        assertEquals(400f, view.left)
        assertEquals(0f, view.top)
        assertEquals(0f, view.laptopX(400f))
        assertEquals(3200f, view.laptopX(2000f))
    }

    @Test
    fun zoomKeepsThePointUnderTheFingers() {
        val x = view.laptopX(900f)
        val y = view.laptopY(300f)
        view.zoomBy(3f, 900f, 300f)
        assertEquals(1.5f, view.scale)
        assertEquals(x, view.laptopX(900f), 0.01f)
        assertEquals(y, view.laptopY(300f), 0.01f)
        view.zoomBy(100f, 900f, 300f)
        assertEquals(Viewport.MAX_ZOOM, view.zoom)
        view.zoomBy(0.0001f, 900f, 300f)
        assertEquals(1f, view.zoom)
        assertEquals(400f, view.left)
    }

    @Test
    fun neverLeavesAGapWhileThereIsMorePicture() {
        view.zoomBy(2f, 1200f, 500f)
        view.panBy(9999f, 9999f)
        assertEquals(0f, view.left)
        assertEquals(0f, view.top)
        view.panBy(-9999f, -9999f)
        assertEquals(3200f, view.laptopX(2400f), 0.01f)
        assertEquals(2000f, view.laptopY(1000f), 0.01f)
    }

    @Test
    fun turningThePhoneKeepsTheMiddle() {
        view.zoomBy(4f, 1200f, 500f)
        view.panBy(-300f, 200f)
        val x = view.laptopX(1200f)
        view.setView(1000, 2400, 0)
        assertEquals(x, view.laptopX(500f), 0.5f)
    }

    @Test
    fun keyboardDoesNotHideWhatIsTypedInto() {
        touch.tap(1200 to 950)
        view.setView(2400, 1000, 500)
        val (x, y) = touch.last!!
        view.reveal(x.toFloat(), y.toFloat(), 48f)
        assertTrue(view.top + y * view.scale <= 500 - 48 + 0.5)
        view.setView(2400, 1000, 0)
        assertEquals(0f, view.top)
    }

    @Test
    fun oneFingerIsPassedOn() {
        touch.down(at(1200 to 500), 0, 0)
        assertEquals(emptyList<String>(), laptop.take()) // a second finger may still come
        time.pass(100)
        touch.move(at(1201 to 500), 10)
        touch.move(at(1201 to 500), 20) // the same place is not worth a packet
        touch.up(at(1201 to 500), 0, 30)
        assertEquals(listOf("down 0 1600,1000", "move 0 1602,1000", "up 0 1602,1000"), laptop.take())
    }

    @Test
    fun cornersCanBeHitButTheRestOfThePhoneIsNotTheLaptop() {
        touch.tap(390 to 0)
        assertEquals(listOf("down 0 0,0", "up 0 0,0"), laptop.take())
        touch.tap(100 to 500)
        assertEquals(emptyList<String>(), laptop.take())
    }

    @Test
    fun twoFingersZoomOnThePhoneOnly() {
        touch.down(at(1000 to 500), 0, 0)
        touch.down(at(1000 to 500, 1200 to 500), 1, 10)
        touch.move(at(900 to 500, 1300 to 500), 20)
        assertEquals(2f, view.zoom, 0.01f)
        touch.up(at(900 to 500, 1300 to 500), 1, 30)
        touch.move(at(950 to 500), 40)
        touch.up(at(950 to 500), 0, 50)
        assertEquals(emptyList<String>(), laptop.take()) // not even a click where the first finger was
        touch.tap(1200 to 500)
        assertEquals(2, laptop.take().size) // the next touch counts again
    }

    @Test
    fun aLateSecondFingerTakesTheFirstBack() {
        touch.down(at(1000 to 500), 0, 0)
        time.pass(200)
        touch.down(at(1000 to 500, 1200 to 500), 1, 200)
        assertEquals(listOf("down 0 1200,1000", "cancel 0 1200,1000"), laptop.take())
    }

    @Test
    fun aQuickSwipeStartsWhereTheFingerDid() {
        touch.down(at(1000 to 500), 0, 0)
        touch.move(at(1000 to 400), 10)
        touch.up(at(1000 to 400), 0, 20)
        time.pass(500)
        assertEquals(listOf("down 0 1200,1000", "move 0 1200,800", "up 0 1200,800"), laptop.take())
    }

    @Test
    fun threeFingersAreForGnome() {
        touch.down(at(1000 to 500), 0, 0)
        touch.down(at(1000 to 500, 1200 to 500), 1, 5)
        laptop.take()
        touch.down(at(1000 to 500, 1200 to 500, 1400 to 500), 2, 10)
        assertEquals(listOf("down 0", "down 1", "down 2"), laptop.take().map { it.substringBeforeLast(' ') })
        touch.move(at(1000 to 400, 1200 to 400, 1400 to 400), 20)
        assertEquals(3, laptop.take().count { it.startsWith("move") })
        assertEquals(1f, view.zoom)
        touch.release()
        assertEquals(3, laptop.take().count { it.startsWith("cancel") })
    }

    @Test
    fun tapsAreClicks() {
        pointer.tap(500 to 500)
        assertEquals(listOf("left down", "left up"), laptop.take())
        time.pass(1000)
        pointer.tap(500 to 500, 700 to 500)
        assertEquals(listOf("right down", "right up"), laptop.take())
        time.pass(1000)
        pointer.tap(500 to 500, 700 to 500, 900 to 500)
        assertEquals(listOf("middle down", "middle up"), laptop.take())
    }

    @Test
    fun theFingerMovesThePointerWithoutPressing() {
        pointer.down(at(500 to 500), 0, 0)
        pointer.move(at(520 to 500), 20)
        pointer.move(at(620 to 500), 1000)
        assertTrue(pointer.pointerX > 1600 + 200) // as far as the finger went on the phone, or more
        assertEquals(1000f, pointer.pointerY)
        pointer.move(at(-99999 to 500), 1020)
        assertEquals(0f, pointer.pointerX)
        pointer.up(at(-99999 to 500), 0, 1030)
        assertTrue(laptop.take().all { it.startsWith("move") })
    }

    @Test
    fun holdingDrags() {
        var felt = 0
        pointer.onHold = { felt++ }
        pointer.down(at(500 to 500), 0, 0)
        time.pass(500)
        assertEquals(1, felt)
        pointer.move(at(600 to 500), 500)
        pointer.move(at(700 to 500), 550)
        pointer.up(at(700 to 500), 0, 600)
        val got = laptop.take()
        assertEquals("left down", got.first())
        assertEquals("left up", got.last())
        assertTrue(got.size > 2)
    }

    @Test
    fun tapThenHoldDragsToo() {
        pointer.tap(500 to 500)
        laptop.take()
        time.pass(100)
        pointer.down(at(500 to 500), 0, time.now)
        pointer.move(at(600 to 500), time.now + 20)
        assertEquals("left down", laptop.take().first())
        pointer.release() // the app was left meanwhile
        assertEquals(listOf("left up"), laptop.take())
    }

    @Test
    fun liftingTheDraggingFingerDropsIt() {
        pointer.down(at(500 to 500), 0, 0)
        time.pass(500)
        pointer.move(at(600 to 500), 500)
        pointer.down(at(600 to 500, 900 to 900), 1, 550)
        laptop.take()
        pointer.up(at(600 to 500, 900 to 900), 0, 600)
        assertEquals(listOf("left up"), laptop.take())
        pointer.move(listOf(Finger(1, 950f, 950f)), 650)
        pointer.up(listOf(Finger(1, 950f, 950f)), 0, 700)
        assertEquals(emptyList<String>(), laptop.take())
    }

    @Test
    fun aThirdFingerCanComeBack() {
        val three = at(1000 to 500, 1200 to 500, 1400 to 500)
        three.indices.forEach { touch.down(three.take(it + 1), it, 0) }
        touch.up(three, 2, 50)
        laptop.take()
        touch.down(three, 2, 100)
        assertEquals(listOf("down 2 2000,1000"), laptop.take())
    }

    @Test
    fun twoFingersScroll() {
        pointer.down(at(500 to 500), 0, 0)
        pointer.down(at(500 to 500, 700 to 500), 1, 5)
        pointer.move(at(500 to 540, 700 to 540), 20)
        assertEquals(listOf("wheel 120"), laptop.take()) // content follows the fingers down
        pointer.move(at(500 to 530, 700 to 530), 40)
        assertEquals(listOf("wheel -30"), laptop.take())
        pointer.move(at(520 to 530, 720 to 530), 60)
        assertEquals(listOf("sideways -60"), laptop.take())
        assertEquals(1f, view.zoom)
        pointer.up(at(520 to 530, 720 to 530), 1, 400)
        pointer.up(at(520 to 530), 0, 410)
        assertEquals(emptyList<String>(), laptop.take())
    }

    @Test
    fun nothingIsHeldAfterwards() {
        pointer.down(at(500 to 500), 0, 0)
        pointer.release()
        time.pass(5000)
        pointer.up(at(500 to 500), 0, 5000)
        assertEquals(emptyList<String>(), laptop.take())
    }
}
