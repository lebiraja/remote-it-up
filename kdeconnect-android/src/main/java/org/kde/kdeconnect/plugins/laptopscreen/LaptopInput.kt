/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

/** What can be done to the laptop. Positions are pixels of its screen. */
interface LaptopInput {
    fun touch(what: Int, finger: Int, x: Int, y: Int)
    fun mouse(flags: Int, x: Int, y: Int)
    fun key(scancode: Int, down: Boolean)
    fun unicode(char: Char, down: Boolean)

    companion object {
        const val TOUCH_DOWN = 0x1
        const val TOUCH_UP = 0x2
        const val TOUCH_MOVE = 0x4
        const val TOUCH_CANCEL = 0x8

        const val MOUSE_MOVE = 0x0800
        const val MOUSE_DOWN = 0x8000
        const val MOUSE_LEFT = 0x1000
        const val MOUSE_RIGHT = 0x2000
        const val MOUSE_MIDDLE = 0x4000
        const val WHEEL = 0x0200
        const val WHEEL_SIDEWAYS = 0x0400
        const val WHEEL_NEGATIVE = 0x0100
    }
}
