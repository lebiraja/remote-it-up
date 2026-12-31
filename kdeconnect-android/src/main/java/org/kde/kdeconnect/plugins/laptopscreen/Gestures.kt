/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class Finger(val id: Int, val x: Float, val y: Float)

/** Turns fingers on the phone into what the laptop should get. Times are in ms, sizes in phone pixels. */
abstract class Gestures(protected val view: Viewport, protected val out: LaptopInput, protected val density: Float) {
    /** Zooms or moves the picture on the phone. */
    var onViewChanged: () -> Unit = {}

    protected val slop = 8 * density

    abstract fun down(fingers: List<Finger>, index: Int, time: Long)
    abstract fun move(fingers: List<Finger>, time: Long)
    abstract fun up(fingers: List<Finger>, index: Int, time: Long)

    /** Lets go of everything that is held on the laptop. */
    abstract fun release()

    protected fun x(finger: Finger) = view.laptopX(finger.x).toInt().coerceIn(0, max(0, view.pictureWidth - 1))
    protected fun y(finger: Finger) = view.laptopY(finger.y).toInt().coerceIn(0, max(0, view.pictureHeight - 1))

    /** Two fingers that zoom and move the picture on the phone */
    protected class Pinch(fingers: List<Finger>) {
        val x = (fingers[0].x + fingers[1].x) / 2
        val y = (fingers[0].y + fingers[1].y) / 2
        val distance = max(1f, hypot(fingers[0].x - fingers[1].x, fingers[0].y - fingers[1].y))
    }

    protected fun follow(before: Pinch, now: Pinch) {
        view.zoomBy(now.distance / before.distance, before.x, before.y)
        view.panBy(now.x - before.x, now.y - before.y)
        onViewChanged()
    }
}

/**
 * The laptop feels the fingers. One finger is passed on as it is. Two zoom and move the picture on
 * the phone. Three and more are passed on again: GNOME has gestures for them.
 */
class TouchGestures(
    view: Viewport,
    out: LaptopInput,
    density: Float,
    private val after: (ms: Long, action: () -> Unit) -> (() -> Unit),
) : Gestures(view, out, density) {
    /** The first finger, until it is clear that no second one comes: GNOME takes back no touch without a click */
    private var waiting: Finger? = null
    private var stopWaiting: () -> Unit = {}
    private val held = LinkedHashMap<Int, Pair<Int, Int>>()
    private var pinch: Pinch? = null
    private var started: Pinch? = null
    private var zoomed = false

    /** The last place that was touched, which a keyboard should not hide */
    var last: Pair<Int, Int>? = null
        private set

    private fun send(what: Int, finger: Finger) {
        val at = x(finger) to y(finger)
        if (what == LaptopInput.TOUCH_DOWN) held[finger.id] = at
        else if (held[finger.id] == null || (what == LaptopInput.TOUCH_MOVE && held[finger.id] == at)) return
        else if (what == LaptopInput.TOUCH_MOVE) held[finger.id] = at
        else held.remove(finger.id)
        last = at
        out.touch(what, finger.id, at.first, at.second)
    }

    private fun begin() {
        stopWaiting()
        waiting?.let { send(LaptopInput.TOUCH_DOWN, it) }
        waiting = null
    }

    override fun down(fingers: List<Finger>, index: Int, time: Long) {
        when (fingers.size) {
            1 -> if (view.isOnPicture(fingers[0].x, fingers[0].y, 24 * density)) {
                waiting = fingers[0]
                stopWaiting = after(SECOND_FINGER_MS, ::begin)
            }
            2 -> {
                release() // the first finger was not meant for the laptop
                pinch = Pinch(fingers)
                started = pinch
                zoomed = false
            }
            in 3..10 -> if (held.isNotEmpty()) {
                send(LaptopInput.TOUCH_DOWN, fingers[index])
            } else if (pinch != null && !zoomed) {
                pinch = null
                fingers.forEach { send(LaptopInput.TOUCH_DOWN, it) }
            }
            else -> Unit
        }
    }

    override fun move(fingers: List<Finger>, time: Long) {
        val before = pinch
        if (before == null) {
            waiting?.let { if (hypot(fingers[0].x - it.x, fingers[0].y - it.y) < slop / 2) return else begin() }
            fingers.forEach { send(LaptopInput.TOUCH_MOVE, it) }
        } else if (fingers.size >= 2) {
            val now = Pinch(fingers)
            val start = started ?: now
            // The third finger of a gesture comes a moment later, so do not start at the first twitch
            if (!zoomed && abs(now.distance - start.distance) < slop && hypot(now.x - start.x, now.y - start.y) < slop) return
            zoomed = true
            follow(before, now)
            pinch = now
        }
    }

    override fun up(fingers: List<Finger>, index: Int, time: Long) {
        begin()
        send(LaptopInput.TOUCH_UP, fingers[index])
        val left = fingers.filterIndexed { i, _ -> i != index }
        if (left.isEmpty()) {
            pinch = null
        } else if (pinch != null && left.size >= 2) {
            pinch = Pinch(left)
        }
    }

    override fun release() {
        stopWaiting()
        waiting = null
        held.forEach { (finger, at) -> out.touch(LaptopInput.TOUCH_CANCEL, finger, at.first, at.second) }
        held.clear()
        pinch = null
    }

    private companion object {
        const val SECOND_FINGER_MS = 70L
    }
}

/**
 * The phone is a touchpad and the picture shows the pointer. Tap clicks, two fingers right-click or
 * scroll or zoom, three middle-click. Holding, or tapping and holding, drags.
 */
class PointerGestures(
    view: Viewport,
    out: LaptopInput,
    density: Float,
    private val after: (ms: Long, action: () -> Unit) -> (() -> Unit),
) : Gestures(view, out, density) {
    var pointerX = 0f
        private set
    var pointerY = 0f
        private set

    /** A drag has begun by holding, which should be felt. */
    var onHold: () -> Unit = {}

    private enum class Doing { NOTHING, POINTING, PAIR, SCROLLING, ZOOMING, DONE }

    private var doing = Doing.NOTHING
    private var start = Finger(0, 0f, 0f)
    private var previous = start
    private var startTime = 0L
    private var previousTime = 0L
    private var lastTap = Long.MIN_VALUE / 2
    private var moved = false
    private var most = 0
    private var pressed = 0
    private var pinch: Pinch? = null
    private var firstPinch: Pinch? = null
    private var restX = 0f
    private var restY = 0f
    private var stopWaiting: () -> Unit = {}

    fun centre() {
        pointerX = view.pictureWidth / 2f
        pointerY = view.pictureHeight / 2f
    }

    private fun mouse(flags: Int) = out.mouse(flags, pointerX.toInt(), pointerY.toInt())

    private fun press(button: Int) {
        pressed = button
        mouse(button or LaptopInput.MOUSE_DOWN)
    }

    private fun letGo() {
        if (pressed != 0) mouse(pressed)
        pressed = 0
    }

    private fun click(button: Int) {
        press(button)
        letGo()
    }

    override fun down(fingers: List<Finger>, index: Int, time: Long) {
        stopWaiting()
        most = max(most, fingers.size)
        when (fingers.size) {
            1 -> {
                doing = Doing.POINTING
                start = fingers[0]
                previous = start
                startTime = time
                previousTime = time
                moved = false
                most = 1
                if (time - lastTap >= TAP_MS) {
                    stopWaiting = after(HOLD_MS) {
                        if (doing == Doing.POINTING && !moved && pressed == 0) {
                            press(LaptopInput.MOUSE_LEFT)
                            onHold()
                        }
                    }
                }
            }
            2 -> if (doing == Doing.POINTING && pressed == 0) {
                doing = Doing.PAIR
                pinch = Pinch(fingers)
                firstPinch = pinch
                restX = 0f
                restY = 0f
            }
            else -> if (doing != Doing.PAIR) doing = Doing.DONE
        }
    }

    override fun move(fingers: List<Finger>, time: Long) {
        when (doing) {
            Doing.POINTING -> fingers.find { it.id == start.id }?.let { point(it, time) }
            Doing.PAIR, Doing.SCROLLING, Doing.ZOOMING -> if (fingers.size == 2) pair(fingers)
            else -> Unit
        }
    }

    private fun point(finger: Finger, time: Long) {
        if (!moved && hypot(finger.x - start.x, finger.y - start.y) < slop) return
        if (!moved) {
            moved = true
            stopWaiting()
            previous = finger // the way to here only told that it moves
            if (startTime - lastTap < TAP_MS && pressed == 0) press(LaptopInput.MOUSE_LEFT) // tapped, then held
            lastTap = Long.MIN_VALUE / 2
        }
        val dx = finger.x - previous.x
        val dy = finger.y - previous.y
        val speed = hypot(dx, dy) / density / max(1L, time - previousTime) // dp per ms
        val gain = (1f + min(2f, speed)) / view.scale
        pointerX = (pointerX + dx * gain).coerceIn(0f, max(0f, view.pictureWidth - 1f))
        pointerY = (pointerY + dy * gain).coerceIn(0f, max(0f, view.pictureHeight - 1f))
        previous = finger
        previousTime = time
        mouse(LaptopInput.MOUSE_MOVE)
        view.reveal(pointerX, pointerY, 48 * density)
        onViewChanged()
    }

    private fun pair(fingers: List<Finger>) {
        val before = pinch ?: return
        val first = firstPinch ?: return
        val now = Pinch(fingers)
        if (doing == Doing.PAIR) {
            val apart = abs(now.distance - first.distance)
            val along = hypot(now.x - first.x, now.y - first.y)
            if (max(apart, along) < slop) return
            doing = if (apart > along) Doing.ZOOMING else Doing.SCROLLING
        }
        if (doing == Doing.ZOOMING) {
            follow(before, now)
        } else {
            restX -= (now.x - before.x) / density * WHEEL_PER_DP
            restY += (now.y - before.y) / density * WHEEL_PER_DP
            restX -= scroll(LaptopInput.WHEEL_SIDEWAYS, restX.toInt())
            restY -= scroll(LaptopInput.WHEEL, restY.toInt())
        }
        pinch = now
    }

    /** Returns how much of [amount] was sent. 120 is one notch of a wheel. */
    private fun scroll(wheel: Int, amount: Int): Int {
        val part = amount.coerceIn(-255, 255)
        if (part > 0) mouse(wheel or part)
        if (part < 0) mouse(wheel or LaptopInput.WHEEL_NEGATIVE or (part and 0xFF))
        return part
    }

    override fun up(fingers: List<Finger>, index: Int, time: Long) {
        stopWaiting()
        if (fingers.size > 1) {
            if (doing == Doing.POINTING && fingers[index].id == start.id) release() // another finger rests on the glass
            return
        }
        val short = time - startTime < TAP_MS
        when {
            pressed != 0 -> letGo()
            doing == Doing.POINTING && !moved && short -> {
                click(LaptopInput.MOUSE_LEFT)
                lastTap = time
            }
            doing == Doing.PAIR && short -> click(if (most >= 3) LaptopInput.MOUSE_MIDDLE else LaptopInput.MOUSE_RIGHT)
        }
        doing = Doing.NOTHING
        pinch = null
    }

    override fun release() {
        stopWaiting()
        letGo()
        doing = Doing.DONE
        pinch = null
    }

    private companion object {
        const val TAP_MS = 250L
        const val HOLD_MS = 450L
        const val WHEEL_PER_DP = 3f
    }
}
