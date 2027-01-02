/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.ui.compose.components

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kde.kdeconnect.ui.compose.KdeTheme
import org.kde.kdeconnect.ui.compose.Lime
import org.kde.kdeconnect.ui.compose.PlexMono
import org.kde.kdeconnect_tp.R

/** How the laptop is reached right now. The drawn line follows it: solid, dotted or broken. */
enum class Route(@StringRes val label: Int) {
    WIFI(R.string.link_wifi),
    BLUETOOTH(R.string.link_bluetooth),
    BOTH(R.string.link_both),
    AWAY(R.string.link_away),
    NONE(R.string.link_none);

    companion object {
        fun of(linkNames: Set<String>): Route {
            val bluetooth = "BluetoothLinkProvider" in linkNames
            val away = "AwayLinkProvider" in linkNames
            val network = linkNames.any { it != "BluetoothLinkProvider" && it != "AwayLinkProvider" }
            return when {
                network && bluetooth -> BOTH
                network -> WIFI
                bluetooth -> BLUETOOTH
                away -> AWAY
                else -> NONE
            }
        }
    }
}

private val EaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

// The two devices are objects, so they keep their own colors in both themes.
private val Glass = Color(0xFF121310)
private val GlassText = Color(0xFFF1F2EC)
private val GlassMuted = Color(0xFFA3A79A)
private val Metal = Color(0xFF3A3D36)
private val MetalLight = Color(0xFF55594F)

/**
 * The laptop and this phone on one desk, with the line that joins them. Everything in it is a
 * reading: the route, both battery levels and what the laptop is playing.
 *
 * @param laptopCharge percent, or null when the laptop has not said
 */
@Composable
fun LinkScene(
    laptopName: String,
    route: Route,
    laptopCharge: Int?,
    laptopCharging: Boolean,
    phoneCharge: Int?,
    modifier: Modifier = Modifier,
) {
    val connected = route != Route.NONE
    // Drawn once when the link comes up, then still.
    val reach = remember { Animatable(0f) }
    LaunchedEffect(connected) { reach.animateTo(if (connected) 1f else 0f, tween(500, easing = EaseOut)) }

    val measurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    val routeLabel = stringResource(route.label)
    val description = if (connected) {
        stringResource(R.string.link_scene_description, laptopName, routeLabel) +
            (laptopCharge?.let { ". " + stringResource(if (laptopCharging) R.string.laptop_charging else R.string.laptop_battery, it) } ?: "")
    } else {
        stringResource(R.string.link_scene_away, laptopName)
    }

    Canvas(
        modifier
            .fillMaxWidth()
            .height(164.dp)
            .semantics { contentDescription = description }
    ) {
        val desk = size.height - 8.dp.toPx()
        val screenHeight = minOf(140.dp.toPx(), size.width * 0.58f / 1.5f)
        val screenWidth = screenHeight * 1.5f
        val phoneHeight = 92.dp.toPx()
        val phoneWidth = 46.dp.toPx()
        val baseOverhang = 14.dp.toPx()
        val baseHeight = 9.dp.toPx()
        val laptopLeft = baseOverhang
        val phoneLeft = size.width - phoneWidth

        drawLine(colors.outline.copy(alpha = 0.35f), Offset(0f, desk), Offset(size.width, desk), 1.dp.toPx())

        // The line leaves the laptop's side and enters the phone's, level with the middle of the phone.
        val y = desk - phoneHeight / 2
        val from = laptopLeft + screenWidth + 8.dp.toPx()
        val to = phoneLeft - 8.dp.toPx()
        drawLink(route, reach.value, from, to, y, MaterialLine(if (colors.background.red < 0.5f) Lime else colors.primary, colors.outline))
        val label = measurer.measure(
            routeLabel, TextStyle(color = colors.onSurfaceVariant, fontFamily = PlexMono, fontSize = 11.sp, lineHeight = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
            maxLines = 3, constraints = Constraints(maxWidth = (to - from).toInt().coerceAtLeast(0)),
        )
        drawText(label, topLeft = Offset((from + to - label.size.width) / 2, y - 10.dp.toPx() - label.size.height))

        drawLaptop(measurer, laptopName, laptopCharge, laptopCharging, connected, laptopLeft, desk, screenWidth, screenHeight, baseOverhang, baseHeight)
        drawPhone(measurer, phoneCharge, phoneLeft, desk, phoneWidth, phoneHeight)
    }
}

private class MaterialLine(val live: Color, val idle: Color)

private fun DrawScope.drawLink(route: Route, reach: Float, from: Float, to: Float, y: Float, line: MaterialLine) {
    val width = 2.5.dp.toPx()
    val end = from + (to - from) * reach
    when (route) {
        Route.NONE -> {
            // Broken: two short ends that do not meet.
            val stub = (to - from) * 0.28f
            drawLine(line.idle, Offset(from, y), Offset(from + stub, y), width, StrokeCap.Round)
            drawLine(line.idle, Offset(to - stub, y), Offset(to, y), width, StrokeCap.Round)
            return
        }
        Route.BLUETOOTH -> drawLine(
            line.live, Offset(from, y), Offset(end, y), width * 1.4f, StrokeCap.Round,
            PathEffect.dashPathEffect(floatArrayOf(0.1f, 8.dp.toPx())),
        )
        else -> drawLine(line.live, Offset(from, y), Offset(end, y), width, StrokeCap.Round)
    }
    drawCircle(line.live, 4.dp.toPx(), Offset(from, y))
    if (reach > 0.95f) drawCircle(line.live, 4.dp.toPx(), Offset(to, y))
}

private fun DrawScope.drawLaptop(
    measurer: TextMeasurer, name: String, charge: Int?, charging: Boolean, on: Boolean,
    left: Float, desk: Float, width: Float, height: Float, overhang: Float, baseHeight: Float,
) {
    val top = desk - baseHeight - height
    val corner = CornerRadius(10.dp.toPx())
    val lid = Path().apply { addRoundRect(RoundRect(left, top, left + width, top + height, corner, corner, CornerRadius.Zero, CornerRadius.Zero)) }
    drawPath(lid, Glass)
    drawPath(lid, Metal, style = Stroke(2.dp.toPx()))

    val baseCorner = CornerRadius(6.dp.toPx())
    val small = CornerRadius(1.dp.toPx())
    val base = Path().apply { addRoundRect(RoundRect(left - overhang, desk - baseHeight, left + width + overhang, desk, small, small, baseCorner, baseCorner)) }
    drawPath(base, Metal)
    drawLine(MetalLight, Offset(left - overhang, desk - baseHeight), Offset(left + width + overhang, desk - baseHeight), 1.dp.toPx())
    val notch = 30.dp.toPx()
    drawRoundRect(Glass, Offset(left + width / 2 - notch / 2, desk - baseHeight), Size(notch, 3.dp.toPx()), CornerRadius(2.dp.toPx()))

    val pad = 14.dp.toPx()
    val room = Constraints(maxWidth = (width - pad * 2).toInt())
    val title = measurer.measure(name, TextStyle(color = if (on) GlassText else GlassMuted, fontFamily = PlexMono, fontSize = 13.sp), TextOverflow.Ellipsis, maxLines = 1, constraints = room)
    drawText(title, topLeft = Offset(left + pad, top + pad))
    if (!on || charge == null) return

    val figure = measurer.measure("$charge%", TextStyle(color = GlassText, fontFamily = PlexMono, fontSize = 30.sp))
    val bar = 4.dp.toPx()
    val barTop = top + height - pad - bar
    drawText(figure, topLeft = Offset(left + pad, barTop - 6.dp.toPx() - figure.size.height))
    drawRoundRect(Metal, Offset(left + pad, barTop), Size(width - pad * 2, bar), CornerRadius(bar / 2))
    drawRoundRect(if (charging) Lime else GlassText, Offset(left + pad, barTop), Size((width - pad * 2) * charge / 100f, bar), CornerRadius(bar / 2))
}

private fun DrawScope.drawPhone(measurer: TextMeasurer, charge: Int?, left: Float, desk: Float, width: Float, height: Float) {
    val top = desk - height
    val corner = CornerRadius(9.dp.toPx())
    drawRoundRect(Glass, Offset(left, top), Size(width, height), corner)
    drawRoundRect(Metal, Offset(left, top), Size(width, height), corner, Stroke(2.dp.toPx()))
    drawCircle(MetalLight, 2.dp.toPx(), Offset(left + width / 2, top + 9.dp.toPx()))
    if (charge == null) return
    val figure = measurer.measure("$charge", TextStyle(color = GlassText, fontFamily = PlexMono, fontSize = 14.sp))
    val pad = 9.dp.toPx()
    val bar = 3.dp.toPx()
    val barTop = desk - pad - bar
    drawText(figure, topLeft = Offset(left + pad, barTop - 3.dp.toPx() - figure.size.height))
    drawRoundRect(Metal, Offset(left + pad, barTop), Size(width - pad * 2, bar), CornerRadius(bar / 2))
    drawRoundRect(GlassText, Offset(left + pad, barTop), Size((width - pad * 2) * charge / 100f, bar), CornerRadius(bar / 2))
}

/** The same line at list size: this phone on the left, the laptop on the right. */
@Composable
fun LinkMark(route: Route, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.size(width = 32.dp, height = 24.dp)) {
        val edge = 5.dp.toPx()
        drawLink(route, 1f, edge, size.width - edge, size.height / 2, MaterialLine(if (colors.background.red < 0.5f) Lime else colors.primary, colors.outline))
    }
}

@KdePortraitThemePreviews
@Composable
private fun LinkScenePreview() {
    KdeTheme(LocalContext.current) {
        LinkScene("rog", Route.WIFI, laptopCharge = 84, laptopCharging = false, phoneCharge = 61)
    }
}
