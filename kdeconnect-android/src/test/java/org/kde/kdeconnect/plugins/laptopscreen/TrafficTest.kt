/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficTest {
    @Test
    fun countsWhatCame() {
        val both = Traffic().with(1_500_000, true).with(1_700_000, false)
        assertEquals(3, both.megabytes)
        assertFalse(both.slow)
    }

    @Test
    fun saysItOnceForEach500Megabytes() {
        val before = Traffic(499_000_000)
        val after = before.with(2_000_000, false)
        assertTrue(after.isMuchSince(before))
        assertFalse(after.with(2_000_000, false).isMuchSince(after))
    }
}
