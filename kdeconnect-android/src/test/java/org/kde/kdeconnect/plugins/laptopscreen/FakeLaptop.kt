/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import org.kde.kdeconnect.plugins.laptopscreen.LaptopInput.Companion.MOUSE_DOWN

/** Writes down what a laptop would get. */
class FakeLaptop : LaptopInput {
    val got = mutableListOf<String>()
    fun take() = got.toList().also { got.clear() }

    override fun touch(what: Int, finger: Int, x: Int, y: Int) {
        val name = mapOf(1 to "down", 2 to "up", 4 to "move", 8 to "cancel")[what]
        got += "$name $finger $x,$y"
    }

    override fun mouse(flags: Int, x: Int, y: Int) {
        val wheel = (flags and 0xFF) - if (flags and LaptopInput.WHEEL_NEGATIVE != 0) 256 else 0
        got += when {
            flags and LaptopInput.WHEEL != 0 -> "wheel $wheel"
            flags and LaptopInput.WHEEL_SIDEWAYS != 0 -> "sideways $wheel"
            flags == LaptopInput.MOUSE_MOVE -> "move $x,$y"
            else -> {
                val button = mapOf(LaptopInput.MOUSE_LEFT to "left", LaptopInput.MOUSE_RIGHT to "right", LaptopInput.MOUSE_MIDDLE to "middle")[flags and MOUSE_DOWN.inv()]
                "$button ${if (flags and MOUSE_DOWN != 0) "down" else "up"}"
            }
        }
    }

    override fun key(scancode: Int, down: Boolean) {
        got += (if (down) "+" else "-") + scancode.toString(16)
    }

    override fun unicode(char: Char, down: Boolean) {
        if (down) got += "'$char'"
    }
}

/** Time that only passes when told */
class FakeTime {
    private class Task(val at: Long, val action: () -> Unit)
    private val tasks = mutableListOf<Task>()
    var now = 0L
        private set

    fun after(ms: Long, action: () -> Unit): () -> Unit {
        val task = Task(now + ms, action)
        tasks += task
        return { tasks -= task }
    }

    fun pass(ms: Long) {
        val until = now + ms
        while (true) {
            val next = tasks.filter { it.at <= until }.minByOrNull { it.at } ?: break
            tasks -= next
            now = next.at
            next.action()
        }
        now = until
    }
}
