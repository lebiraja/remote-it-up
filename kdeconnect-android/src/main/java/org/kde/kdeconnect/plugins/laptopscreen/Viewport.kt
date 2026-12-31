/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import kotlin.math.min

/** Where the laptop's picture is on the phone. Zooming only changes this, not the laptop. */
class Viewport {
    var pictureWidth = 0
        private set
    var pictureHeight = 0
        private set
    private var width = 0
    private var height = 0

    /** How much of the lower edge is under the keyboard */
    private var covered = 0

    var zoom = 1f
        private set
    var left = 0f
        private set
    var top = 0f
        private set

    /** Phone pixels per laptop pixel */
    val scale: Float
        get() = if (pictureWidth == 0 || width == 0) 1f else zoom * min(width.toFloat() / pictureWidth, height.toFloat() / pictureHeight)

    fun setPicture(width: Int, height: Int) {
        if (width == pictureWidth && height == pictureHeight) return
        pictureWidth = width
        pictureHeight = height
        zoom = 1f
        place()
    }

    fun setView(width: Int, height: Int, covered: Int) {
        // Keep what is in the middle there when the phone is turned
        val x = laptopX(this.width / 2f)
        val y = laptopY(this.height / 2f)
        val turned = width != this.width || height != this.height
        this.width = width
        this.height = height
        this.covered = covered
        if (turned) {
            left = width / 2f - x * scale
            top = height / 2f - y * scale
        }
        place()
    }

    fun laptopX(x: Float): Float = (x - left) / scale
    fun laptopY(y: Float): Float = (y - top) / scale

    /** Whether a finger there means the picture. The edge is generous, or corners would be hard to hit. */
    fun isOnPicture(x: Float, y: Float, margin: Float): Boolean =
        x > left - margin && y > top - margin &&
            x < left + pictureWidth * scale + margin && y < top + pictureHeight * scale + margin

    /** Zooms around a point on the phone, which keeps its place. */
    fun zoomBy(factor: Float, x: Float, y: Float) {
        val fixedX = laptopX(x)
        val fixedY = laptopY(y)
        zoom = (zoom * factor).coerceIn(1f, MAX_ZOOM)
        left = x - fixedX * scale
        top = y - fixedY * scale
        place()
    }

    fun panBy(x: Float, y: Float) {
        left += x
        top += y
        place()
    }

    /** Moves the picture as little as needed to show a point of the laptop, [margin] away from the edges. */
    fun reveal(laptopX: Float, laptopY: Float, margin: Float) {
        val x = left + laptopX * scale
        val y = top + laptopY * scale
        val visible = height - covered
        if (x < margin) left += margin - x else if (x > width - margin) left -= x - (width - margin)
        if (y < margin) top += margin - y else if (y > visible - margin) top -= y - (visible - margin)
        place()
    }

    private fun place() {
        left = fit(left, pictureWidth * scale, width)
        top = fit(top, pictureHeight * scale, height - covered)
    }

    /** No gap at one side while there is more picture at the other */
    private fun fit(start: Float, length: Float, room: Int): Float =
        if (length <= room) (room - length) / 2 else start.coerceIn(room - length, 0f)

    companion object {
        const val MAX_ZOOM = 6f
    }
}
