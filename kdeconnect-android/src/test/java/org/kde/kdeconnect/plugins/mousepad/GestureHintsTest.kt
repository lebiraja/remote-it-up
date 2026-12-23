/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import org.junit.Assert.assertEquals
import org.junit.Test
import org.kde.kdeconnect_tp.R

class GestureHintsTest {

    @Test
    fun followsTheTapSettings() {
        val hints = gestureHints("left", "middle", "right", doubleTapDrag = true).toMap()
        assertEquals(R.string.pad_left_click, hints[R.string.pad_tap])
        assertEquals(R.string.pad_middle_click, hints[R.string.pad_two_finger_tap])
        assertEquals(R.string.pad_right_click, hints[R.string.pad_three_finger_tap])
        assertEquals(R.string.pad_drag, hints[R.string.pad_double_tap_slide])
    }

    @Test
    fun leavesOutGesturesThatDoNothing() {
        val gestures = gestureHints("left", "none", null, doubleTapDrag = false).map { it.first }
        assertEquals(listOf(R.string.pad_tap, R.string.pad_two_finger_slide, R.string.pad_hold_slide), gestures)
    }
}
