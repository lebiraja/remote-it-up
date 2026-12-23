/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.util.AttributeSet
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import androidx.annotation.StringRes
import org.kde.kdeconnect_tp.R

/** What each gesture does with the current settings, in the order they are worth learning. */
internal fun gestureHints(
    singleTap: String?, doubleTap: String?, tripleTap: String?, doubleTapDrag: Boolean,
): List<Pair<Int, Int>> = listOfNotNull(
    clickLabel(singleTap)?.let { R.string.pad_tap to it },
    clickLabel(doubleTap)?.let { R.string.pad_two_finger_tap to it },
    clickLabel(tripleTap)?.let { R.string.pad_three_finger_tap to it },
    R.string.pad_two_finger_slide to R.string.pad_scroll,
    (if (doubleTapDrag) R.string.pad_double_tap_slide else R.string.pad_hold_slide) to R.string.pad_drag,
)

@StringRes
private fun clickLabel(action: String?): Int? = when (action) {
    "left" -> R.string.pad_left_click
    "right" -> R.string.pad_right_click
    "middle" -> R.string.pad_middle_click
    else -> null
}

/**
 * The surface of the touchpad. It draws the link line under each finger and nothing else: the
 * gestures are handled by [MousePadActivity], which passes a copy of every touch to [follow].
 */
class TouchpadView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private class Point(val x: Float, val y: Float, val time: Long)

    private val density = resources.displayMetrics.density
    private val outerCorner = 20 * density
    private val innerCorner = 4 * density
    private val outline = Path()
    private val trails = SparseArray<ArrayDeque<Point>>()
    private val origin = IntArray(2)

    private val surface = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.riu_card) }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.riu_primary)
        strokeCap = Paint.Cap.ROUND
    }

    /** True while the mouse button is held down on the laptop, so a drag cannot go unnoticed. */
    var holding = false
        set(value) {
            field = value
            invalidate()
        }

    /** Whether the click buttons sit right below, which squares off the lower corners. */
    var joined = true
        set(value) {
            field = value
            updateOutline()
            invalidate()
        }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = updateOutline()

    private fun updateOutline() {
        val low = if (joined) innerCorner else outerCorner
        val half = density
        outline.rewind()
        outline.addRoundRect(
            half, half, width - half, height - half,
            floatArrayOf(outerCorner, outerCorner, outerCorner, outerCorner, low, low, low, low),
            Path.Direction.CW,
        )
    }

    /** @param event in window coordinates */
    fun follow(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                getLocationInWindow(origin)
                val i = event.actionIndex
                val x = event.getX(i) - origin[0]
                val y = event.getY(i) - origin[1]
                if (x < 0 || y < 0 || x > width || y > height) return
                trails.put(event.getPointerId(i), ArrayDeque(listOf(Point(x, y, event.eventTime))))
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until event.pointerCount) {
                val trail = trails[event.getPointerId(i)] ?: continue
                for (h in 0 until event.historySize) {
                    trail.add(Point(event.getHistoricalX(i, h) - origin[0], event.getHistoricalY(i, h) - origin[1], event.getHistoricalEventTime(h)))
                }
                trail.add(Point(event.getX(i) - origin[0], event.getY(i) - origin[1], event.eventTime))
            }
            MotionEvent.ACTION_CANCEL -> trails.clear()
        }
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawPath(outline, surface)
        edge.color = context.getColor(if (holding) R.color.riu_primary else R.color.riu_track)
        edge.strokeWidth = density * if (holding) 2 else 1
        canvas.drawPath(outline, edge)

        val now = SystemClock.uptimeMillis()
        canvas.save()
        canvas.clipPath(outline)
        for (t in trails.size() - 1 downTo 0) {
            val trail = trails.valueAt(t)
            while (trail.isNotEmpty() && now - trail.first().time > FADE_MS) trail.removeFirst()
            if (trail.isEmpty()) {
                // A resting finger ends up here too. Its next move has to start a new trail.
                continue
            }
            for (i in trail.indices) {
                val strength = 1 - (now - trail[i].time).coerceAtLeast(0) / FADE_MS.toFloat()
                // Thins out instead of fading, since see-through pieces show where they overlap
                line.strokeWidth = density * 5 * strength
                val from = trail[maxOf(i - 1, 0)]
                canvas.drawLine(from.x, from.y, trail[i].x, trail[i].y, line)
            }
        }
        canvas.restore()
        // Redraws only until the last line has faded, so an idle pad costs nothing.
        if ((0 until trails.size()).any { trails.valueAt(it).isNotEmpty() }) postInvalidateOnAnimation()
    }

    private companion object {
        const val FADE_MS = 350L
    }
}
