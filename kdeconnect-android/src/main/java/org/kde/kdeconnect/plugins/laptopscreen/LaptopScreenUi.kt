/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier as Ui
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import org.kde.kdeconnect.ui.compose.KdeTheme
import org.kde.kdeconnect.ui.compose.PlexMono
import org.kde.kdeconnect_tp.R

class BarState(
    val keyboard: Boolean,
    val onlyLook: Boolean,
    val asTouchpad: Boolean,
    val crowded: Boolean,
    val saving: Boolean,
    val traffic: Traffic,
)

enum class BarButton { KEYBOARD, MODE, LOOK, SAVE, LOCK, END }

/** Dark whatever the phone uses: a white page around a picture is hard to look at. */
@Composable
private fun DarkTheme(content: @Composable () -> Unit) {
    val dark = Configuration(LocalConfiguration.current).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
    }
    CompositionLocalProvider(LocalConfiguration provides dark) { KdeTheme(LocalContext.current, content) }
}

@Composable
fun LaptopScreenUi(
    screen: ScreenView,
    session: ScreenSession,
    laptop: String,
    bar: BarState,
    onPress: (BarButton) -> Unit,
    onHelp: (Ending.Help) -> Unit,
) = DarkTheme {
    val state by session.state.collectAsState()
    val shown = state is ScreenSession.State.Live || (state is ScreenSession.State.Returning && session.wasLive)
    Box(Ui.fillMaxSize()) {
        AndroidView({ screen }, Ui.fillMaxSize())
        if (shown) {
            Controls(screen.typing, bar, onPress)
            val slow = bar.traffic.slow
            var saySlow by remember { mutableStateOf(false) }
            var said by rememberSaveable { mutableStateOf(false) } // a line in between changes its mind often
            LaunchedEffect(slow) {
                if (slow && !said) {
                    said = true
                    saySlow = true
                    delay(5000)
                }
                saySlow = false
            }
            val place = Ui.align(Alignment.TopCenter)
            if (state is ScreenSession.State.Returning) Sign(R.string.screen_returning, place)
            else if (saySlow) Sign(R.string.screen_slow, place)
        } else {
            Status(state, laptop, onHelp)
        }
    }
}

@Composable
private fun Sign(@StringRes text: Int, place: Ui) {
    Surface(place.windowInsetsPadding(WindowInsets.displayCutout).padding(12.dp), shape = RoundedCornerShape(10.dp)) {
        Text(stringResource(text), Ui.padding(horizontal = 16.dp, vertical = 10.dp))
    }
}

@Composable
private fun Status(state: ScreenSession.State, laptop: String, onHelp: (Ending.Help) -> Unit) {
    val ended = (state as? ScreenSession.State.Ended)?.why
    val (title, help) = when (state) {
        is ScreenSession.State.Ended -> state.why.words
        ScreenSession.State.Question -> R.string.screen_question to R.string.screen_question_help
        ScreenSession.State.Unlocking -> R.string.screen_unlocking to R.string.screen_unlocking_help
        ScreenSession.State.Asking -> R.string.screen_asking to null
        else -> R.string.screen_connecting to null
    }
    Surface(Ui.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Ui.windowInsetsPadding(WindowInsets.displayCutout).padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(title, laptop),
                Ui.widthIn(max = 420.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            if (help != null) {
                Text(
                    stringResource(help, laptop),
                    Ui.widthIn(max = 420.dp).padding(top = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (ended == null) {
                LinearProgressIndicator(Ui.padding(top = 28.dp).width(120.dp))
            } else {
                Row(Ui.padding(top = 28.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (ended.help != Ending.Help.CLOSE) {
                        Button({ onHelp(ended.help) }, shape = RoundedCornerShape(10.dp)) {
                            Text(stringResource(if (ended.help == Ending.Help.UNLOCK) R.string.screen_unlock else R.string.screen_retry))
                        }
                    }
                    TextButton({ onHelp(Ending.Help.CLOSE) }, shape = RoundedCornerShape(10.dp)) { Text(stringResource(R.string.screen_close)) }
                }
            }
        }
    }
}

/**
 * The buttons sit beside the picture, where there is room. If the picture fills that too, they go
 * away after a moment and leave a small handle.
 */
@Composable
private fun Controls(typing: Typing, state: BarState, onPress: (BarButton) -> Unit) {
    val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var open by remember { mutableStateOf(true) }
    var used by remember { mutableStateOf(0) }
    LaunchedEffect(state.crowded, open, used) {
        if (state.crowded && open) {
            delay(4000)
            open = false
        }
    }
    val press = { button: BarButton ->
        used++
        onPress(button)
    }
    Box(Ui.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
        Column(
            Ui.align(if (wide) Alignment.CenterEnd else Alignment.BottomCenter).windowInsetsPadding(WindowInsets.ime)
                .padding(bottom = if (state.keyboard) LaptopScreenActivity.KEYS_HEIGHT_DP.dp else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!state.crowded || open) {
                Surface(
                    Ui.padding(if (wide) 8.dp else 12.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    val buttons = @Composable { BarButtons(state, press) }
                    if (wide) {
                        Column(Ui.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) { buttons() }
                    } else {
                        Row(Ui.padding(4.dp), verticalAlignment = Alignment.CenterVertically) { buttons() }
                    }
                }
            } else {
                val label = stringResource(R.string.screen_bar_show)
                Box(
                    (if (wide) Ui.size(28.dp, 72.dp) else Ui.size(72.dp, 28.dp)).clickable(onClickLabel = label) { open = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        (if (wide) Ui.size(5.dp, 48.dp) else Ui.size(48.dp, 5.dp))
                            .clip(RoundedCornerShape(3.dp))
                            .background(MaterialTheme.colorScheme.onSurfaceVariant),
                    )
                }
            }
        }
        if (state.keyboard) KeyRow(typing, Ui.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.ime))
    }
}

@Composable
private fun BarButtons(state: BarState, onPress: (BarButton) -> Unit) {
    // Next to a keyboard on a phone held sideways there is only room for two
    val narrow = state.keyboard && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    if (!state.onlyLook) {
        BarIcon(R.drawable.riu_keyboard, R.string.screen_bar_keyboard, state.keyboard) { onPress(BarButton.KEYBOARD) }
    }
    if (!state.onlyLook && !narrow) {
        BarIcon(
            if (state.asTouchpad) R.drawable.riu_touchpad else R.drawable.riu_hand,
            if (state.asTouchpad) R.string.screen_bar_touch else R.string.screen_bar_pointer,
        ) { onPress(BarButton.MODE) }
    }
    if (!narrow) BarIcon(R.drawable.riu_eye, if (state.onlyLook) R.string.screen_bar_control else R.string.screen_bar_look, state.onlyLook) { onPress(BarButton.LOOK) }
    if (!narrow) SaveButton(state) { onPress(BarButton.SAVE) }
    if (!narrow) BarIcon(R.drawable.riu_lock, R.string.power_lock) { onPress(BarButton.LOCK) }
    BarIcon(R.drawable.riu_close, R.string.screen_bar_end) { onPress(BarButton.END) }
}

/** With what this visit has used so far below it */
@Composable
private fun SaveButton(state: BarState, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = if (state.saving) colors.primary else colors.onSurface
    Column(
        Ui.size(48.dp).clip(RoundedCornerShape(24.dp)).clickable(onClick = onClick),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painterResource(R.drawable.riu_gauge),
            stringResource(if (state.saving) R.string.screen_bar_save_off else R.string.screen_bar_save),
            Ui.size(20.dp),
            tint = tint,
        )
        Text(
            stringResource(R.string.screen_used, state.traffic.megabytes),
            color = if (state.saving) tint else colors.onSurfaceVariant,
            fontFamily = PlexMono,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun BarIcon(@DrawableRes icon: Int, @StringRes name: Int, on: Boolean = false, onClick: () -> Unit) {
    IconButton(onClick, Ui.size(48.dp)) {
        Icon(
            painterResource(icon),
            stringResource(name),
            tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** What phone keyboards lack. Modifiers light up until the key they are for. */
@Composable
private fun KeyRow(typing: Typing, place: Ui) {
    val stuck by typing.stuck.collectAsState()
    Surface(place.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Ui.height(LaptopScreenActivity.KEYS_HEIGHT_DP.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KeyCap(Key.ESC.label) { typing.tap(Key.ESC) }
            KeyCap(Key.TAB.label) { typing.tap(Key.TAB) }
            Modifier.entries.forEach { modifier -> KeyCap(modifier.label, modifier in stuck) { typing.tap(modifier) } }
            (Key.entries - setOf(Key.ESC, Key.TAB, Key.ENTER, Key.BACKSPACE)).forEach { key -> KeyCap(key.label) { typing.tap(key) } }
        }
    }
}

@Composable
private fun KeyCap(label: String, on: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Ui.padding(horizontal = 2.dp).height(44.dp).widthIn(min = 44.dp).clip(RoundedCornerShape(8.dp))
            .background(if (on) colors.primary else colors.surfaceContainerHighest).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, Ui.padding(horizontal = 10.dp), color = if (on) colors.onPrimary else colors.onSurface, fontFamily = PlexMono, fontSize = 13.sp)
    }
}

/** What happened, and what to do about it */
private val Ending.words: Pair<Int, Int?>
    get() = when (this) {
        Ending.CLOSED -> R.string.screen_end_closed to null
        Ending.STOPPED -> R.string.screen_end_stopped to R.string.screen_help_stopped
        Ending.NOT_GNOME -> R.string.screen_end_not_gnome to R.string.screen_help_not_gnome
        Ending.MISSING -> R.string.screen_end_missing to R.string.screen_help_missing
        Ending.LOCKED -> R.string.screen_end_locked to R.string.screen_help_locked
        Ending.BUSY -> R.string.screen_end_busy to R.string.screen_help_busy
        Ending.GNOME_SHARING -> R.string.screen_end_gnome_sharing to R.string.screen_help_gnome_sharing
        Ending.MIRRORING -> R.string.screen_end_mirroring to R.string.screen_help_mirroring
        Ending.NO_WIFI -> R.string.screen_end_no_wifi to R.string.screen_help_no_wifi
        Ending.DECLINED -> R.string.screen_end_declined to R.string.screen_help_declined
        Ending.BAD_SIGNATURE -> R.string.screen_end_bad_signature to R.string.screen_help_bad_signature
        Ending.PORT -> R.string.screen_end_port to R.string.screen_help_port
        Ending.SERVER_FAILED -> R.string.screen_end_server_failed to R.string.screen_help_server_failed
        Ending.WRONG_LAPTOP -> R.string.screen_end_wrong_laptop to R.string.screen_help_wrong_laptop
        Ending.NO_PICTURE -> R.string.screen_end_no_picture to R.string.screen_help_no_picture
        Ending.NO_ANSWER -> R.string.screen_end_no_answer to R.string.screen_help_no_answer
        Ending.SLEEP -> R.string.screen_end_sleep to R.string.screen_help_sleep
        Ending.LOST -> R.string.screen_end_lost to R.string.screen_help_lost
    }
