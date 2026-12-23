/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mpris

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.res.ResourcesCompat
import org.kde.kdeconnect_tp.R

/**
 * The laptop from the device page, seen closer, with the cover of what it plays on its screen.
 * Without a cover the screen shows [caption]. Keep the colors in sync with LinkScene.kt
 */
class LaptopScreenView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var art: Bitmap? = null
        set(value) {
            if (field === value) return
            field = value
            invalidate()
        }

    var caption: String = ""
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF121310.toInt() }
    private val metal = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3A3D36.toInt() }
    private val rim = Paint(metal).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
    }
    private val shine = Paint().apply {
        color = 0xFF55594F.toInt()
        strokeWidth = density
    }
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFA3A79A.toInt()
        typeface = ResourcesCompat.getFont(context, R.font.plex_mono)
        textSize = 14 * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }

    private val lid = RectF()
    private val base = RectF()
    private val target = RectF()
    private val lidPath = Path()
    private val basePath = Path()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val overhang = 16 * density
        val baseHeight = 12 * density
        val lidWidth = minOf(w - overhang * 2, (h - baseHeight) * ASPECT, MAX_WIDTH * density).coerceAtLeast(0f)
        val lidHeight = lidWidth / ASPECT
        val left = (w - lidWidth) / 2
        val top = (h - lidHeight - baseHeight).coerceAtLeast(0f) / 2
        lid.set(left, top, left + lidWidth, top + lidHeight)
        base.set(left - overhang, lid.bottom, lid.right + overhang, lid.bottom + baseHeight)

        val round = 12 * density
        lidPath.rewind()
        lidPath.addRoundRect(lid, floatArrayOf(round, round, round, round, 0f, 0f, 0f, 0f), Path.Direction.CW)
        val low = 8 * density
        basePath.rewind()
        basePath.addRoundRect(base, floatArrayOf(0f, 0f, 0f, 0f, low, low, low, low), Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        if (lid.isEmpty) return
        canvas.drawPath(lidPath, glass)

        val cover = art
        if (cover != null && cover.width > 0 && cover.height > 0) {
            val room = 10 * density
            val scale = minOf((lid.width() - room * 2) / cover.width, (lid.height() - room * 2) / cover.height)
            val halfWidth = cover.width * scale / 2
            val halfHeight = cover.height * scale / 2
            target.set(lid.centerX() - halfWidth, lid.centerY() - halfHeight, lid.centerX() + halfWidth, lid.centerY() + halfHeight)
            canvas.drawBitmap(cover, null, target, picture)
        } else if (caption.isNotEmpty()) {
            val fits = text.breakText(caption, true, lid.width() - 32 * density, null)
            canvas.drawText(caption, 0, fits, lid.centerX(), lid.centerY() + text.textSize / 3, text)
        }

        canvas.drawPath(lidPath, rim)
        canvas.drawPath(basePath, metal)
        canvas.drawLine(base.left, base.top, base.right, base.top, shine)
        val notch = 24 * density
        canvas.drawRoundRect(lid.centerX() - notch, base.top, lid.centerX() + notch, base.top + 4 * density, 2 * density, 2 * density, glass)
    }

    private companion object {
        const val ASPECT = 1.5f
        const val MAX_WIDTH = 480
    }
}
