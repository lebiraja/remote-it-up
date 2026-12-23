/*
 * SPDX-FileCopyrightText: 2024 Albert Vaca Cintora <albertvaka@gmail.com>
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.ui.compose

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kde.kdeconnect.ui.ThemeUtil
import org.kde.kdeconnect_tp.R

/** The one accent. It marks the live link and the main action, nothing else. */
val Lime = Color(0xFFD4F25A)
val OnLime = Color(0xFF171815)

val PlexMono = FontFamily(Font(R.font.plex_mono))

private fun plex(weight: FontWeight) =
    Font(R.font.plex_sans, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

private val PlexSans = FontFamily(plex(FontWeight.Normal), plex(FontWeight.Medium), plex(FontWeight.SemiBold))

// Keep both schemes in sync with values/colors_riu.xml and values-night/colors_riu.xml
private val LightColors = lightColorScheme(
    primary = Color(0xFF4A5A00),
    onPrimary = Color.White,
    primaryContainer = Lime,
    onPrimaryContainer = OnLime,
    secondary = Color(0xFF53564D),
    onSecondary = Color(0xFFF5F5F1),
    secondaryContainer = Color(0xFFEBECE6),
    onSecondaryContainer = Color(0xFF171815),
    tertiary = Color(0xFF4A5A00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEBECE6),
    onTertiaryContainer = Color(0xFF171815),
    background = Color(0xFFF5F5F1),
    onBackground = Color(0xFF171815),
    surface = Color(0xFFF5F5F1),
    onSurface = Color(0xFF171815),
    surfaceVariant = Color(0xFFEBECE6),
    onSurfaceVariant = Color(0xFF53564D),
    surfaceContainerLowest = Color(0xFFF5F5F1),
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFEBECE6),
    outline = Color(0xFF6A6D63),
    outlineVariant = Color(0x14171815),
    error = Color(0xFFB3261E),
)

private val DarkColors = darkColorScheme(
    primary = Lime,
    onPrimary = OnLime,
    primaryContainer = Lime,
    onPrimaryContainer = OnLime,
    secondary = Color(0xFFA3A79A),
    onSecondary = Color(0xFF0E0F0D),
    secondaryContainer = Color(0xFF232521),
    onSecondaryContainer = Color(0xFFF1F2EC),
    tertiary = Lime,
    onTertiary = OnLime,
    tertiaryContainer = Color(0xFF232521),
    onTertiaryContainer = Color(0xFFF1F2EC),
    background = Color(0xFF0E0F0D),
    onBackground = Color(0xFFF1F2EC),
    surface = Color(0xFF0E0F0D),
    onSurface = Color(0xFFF1F2EC),
    surfaceVariant = Color(0xFF232521),
    onSurfaceVariant = Color(0xFFA3A79A),
    surfaceContainerLowest = Color(0xFF0E0F0D),
    surfaceContainerLow = Color(0xFF171816),
    surfaceContainer = Color(0xFF171816),
    surfaceContainerHigh = Color(0xFF171816),
    surfaceContainerHighest = Color(0xFF232521),
    outline = Color(0xFF8A8E81),
    outlineVariant = Color(0x14F1F2EC),
    error = Color(0xFFF2796F),
)

private fun TextStyle.plex() = copy(fontFamily = PlexSans, letterSpacing = 0.sp)

private val PlexTypography = with(Typography()) {
    copy(
        displayLarge = displayLarge.plex(),
        displayMedium = displayMedium.plex(),
        displaySmall = displaySmall.plex(),
        headlineLarge = headlineLarge.plex(),
        headlineMedium = headlineMedium.plex(),
        headlineSmall = headlineSmall.plex(),
        titleLarge = titleLarge.plex().copy(fontSize = 20.sp, fontWeight = FontWeight.Medium),
        titleMedium = titleMedium.plex(),
        titleSmall = titleSmall.plex(),
        bodyLarge = bodyLarge.plex(),
        bodyMedium = bodyMedium.plex(),
        bodySmall = bodySmall.plex(),
        labelLarge = labelLarge.plex(),
        labelMedium = labelMedium.plex(),
        labelSmall = labelSmall.plex(),
    )
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

@Composable
fun KdeTheme(@Suppress("UNUSED_PARAMETER") context: Context, content: @Composable () -> Unit) {
    val colorScheme = (if (isSystemInDarkTheme()) DarkColors else LightColors)
        .let { if (ThemeUtil.isBlack) it.copy(background = Color.Black, surface = Color.Black) else it }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = PlexTypography,
        shapes = AppShapes,
        content = content,
    )
}
