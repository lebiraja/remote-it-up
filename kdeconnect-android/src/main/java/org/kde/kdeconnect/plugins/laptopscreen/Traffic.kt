/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

/** What one visit to the laptop's screen has used, and whether the line is too slow for all pictures. */
data class Traffic(val bytes: Long = 0, val slow: Boolean = false) {
    fun with(more: Int, slow: Boolean) = Traffic(bytes + more, slow)

    val megabytes get() = bytes / 1_000_000

    /** Whether the step from [before] to this one went past what is worth a word on mobile data. */
    fun isMuchSince(before: Traffic) = bytes / MUCH > before.bytes / MUCH

    private companion object {
        const val MUCH = 500_000_000L
    }
}
