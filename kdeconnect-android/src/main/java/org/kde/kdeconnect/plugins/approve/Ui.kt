/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import android.app.Activity
import android.graphics.Typeface
import org.kde.kdeconnect_tp.R
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Terminal-dark, one lime accent. Kept to a handful of helpers on purpose. */
class Ui(private val a: Activity) {
    private val density = a.resources.displayMetrics.density
    fun dp(v: Int) = (v * density).toInt()

    fun page(vararg views: View) {
        val column = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(48), dp(28), dp(32))
            views.forEach { addView(it) }
        }
        a.setContentView(ScrollView(a).apply {
            isFillViewport = true
            fitsSystemWindows = true
            addView(column)
        })
    }

    fun text(s: String, size: Float, color: Int = TEXT, top: Int = 0, mono: Boolean = false, bold: Boolean = false) =
        TextView(a).apply {
            text = s
            textSize = size
            setTextColor(color)
            setLineSpacing(0f, 1.2f)
            typeface = Typeface.create(a.resources.getFont(if (mono) R.font.plex_mono else R.font.plex_sans), if (bold) 500 else 400, false)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }
        }

    fun code(s: String, top: Int) = text(s, 18f, TEXT, top, mono = true).apply {
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = GradientDrawable().apply { setColor(PANEL); cornerRadius = dp(12).toFloat() }
        setTextIsSelectable(false)
    }

    fun button(label: String, top: Int, primary: Boolean = true, onTap: () -> Unit) = Button(a).apply {
        text = label
        isAllCaps = false
        typeface = Typeface.create(a.resources.getFont(R.font.plex_sans), 500, false)
        textSize = 17f
        gravity = Gravity.CENTER
        stateListAnimator = null
        setTextColor(if (primary) BACK else TEXT)
        background = GradientDrawable().apply { setColor(if (primary) LIME else PANEL); cornerRadius = dp(12).toFloat() }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(56)).apply { topMargin = dp(top) }
        setOnClickListener { onTap() }
    }

    companion object {
        const val BACK = 0xFF0E0F0D.toInt()
        const val PANEL = 0xFF1C1E1A.toInt()
        const val TEXT = 0xFFF1F2EC.toInt()
        const val MUTED = 0xFFA3A79A.toInt()
        const val LIME = 0xFFD4F25A.toInt()
    }
}
