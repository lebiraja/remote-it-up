/*
 * SPDX-FileCopyrightText: 2026 Saul Cintero Chocarro <scintero@gmail.com>
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.ui.compose.screen.device

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kde.kdeconnect.extensions.safeDrawingBottomPadding
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.ui.compose.KdeTheme
import org.kde.kdeconnect.ui.compose.PlexMono
import org.kde.kdeconnect.ui.compose.components.KdeThemePreviews
import org.kde.kdeconnect.ui.compose.components.LinkScene
import org.kde.kdeconnect.ui.compose.components.Route
import org.kde.kdeconnect_tp.R

/** Something the phone can do to the laptop. [reading] is a short live value shown at the end of the row. */
data class DeviceAction(
    val name: String,
    @param:DrawableRes val icon: Int,
    val main: Boolean = false,
    val reading: String? = null,
    val onClick: () -> Unit,
)

data class NowPlaying(val title: String, val artist: String, val isPlaying: Boolean)

data class LaptopState(
    val name: String,
    val route: Route,
    val charge: Int?,
    val isCharging: Boolean,
    val phoneCharge: Int?,
    val nowPlaying: NowPlaying?,
)

private val PageWidth = 560.dp

@Composable
fun PluginsScreen(
    laptop: LaptopState,
    actions: List<DeviceAction>,
    pluginsNeedPermissions: List<Plugin>,
    pluginsNeedOptionalPermissions: List<Plugin>,
    onOpenMedia: () -> Unit,
    onPlayPause: () -> Unit,
    actionNeedPermissions: (plugin: Plugin) -> Unit,
    actionNeedOptionalPermissions: (plugin: Plugin) -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(state = rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 12.dp, bottom = safeDrawingBottomPadding().calculateBottomPadding() + 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = PageWidth)) {
                LinkScene(laptop.name, laptop.route, laptop.charge, laptop.isCharging, laptop.phoneCharge)

                laptop.nowPlaying?.let { NowPlayingRow(it, onOpenMedia, onPlayPause) }

                val (main, others) = actions.partition { it.main }
                Row(
                    modifier = Modifier.padding(top = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    main.forEachIndexed { index, action -> MainAction(action, accent = index == 0, Modifier.weight(1f)) }
                }

                if (others.isNotEmpty()) {
                    RowGroup(Modifier.padding(top = 12.dp)) {
                        others.forEachIndexed { index, action ->
                            if (index > 0) RowDivider()
                            ActionRow(action)
                        }
                    }
                }
                PermissionRows(stringResource(R.string.plugins_need_permission), pluginsNeedPermissions, actionNeedPermissions)
                PermissionRows(stringResource(R.string.plugins_need_optional_permission), pluginsNeedOptionalPermissions, actionNeedOptionalPermissions)
            }
        }
    }
}

@Composable
private fun NowPlayingRow(playing: NowPlaying, onOpen: () -> Unit, onPlayPause: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onOpen)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(playing.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (playing.artist.isNotEmpty()) {
                Text(
                    playing.artist, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = onPlayPause) {
            Icon(
                painterResource(if (playing.isPlaying) R.drawable.riu_pause else R.drawable.riu_play),
                contentDescription = stringResource(if (playing.isPlaying) R.string.mpris_pause else R.string.mpris_play),
            )
        }
    }
}

@Composable
private fun MainAction(action: DeviceAction, accent: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val ink = if (accent) colors.onPrimaryContainer else colors.onSurface
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.large)
            .background(if (accent) colors.primaryContainer else colors.surfaceContainer)
            .then(if (accent) Modifier else Modifier.border(1.dp, colors.outlineVariant, MaterialTheme.shapes.large))
            .clickable(role = Role.Button, onClick = action.onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        Icon(painterResource(action.icon), contentDescription = null, tint = ink)
        Text(action.name, color = ink, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun RowGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.large)
    ) { content() }
}

@Composable
fun RowDivider() = HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun ActionRow(action: DeviceAction) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = action.onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(painterResource(action.icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(action.name, Modifier.weight(1f), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        action.reading?.let {
            Text(it, fontFamily = PlexMono, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PermissionRows(title: String, plugins: List<Plugin>, action: (Plugin) -> Unit) {
    if (plugins.isEmpty()) return
    Text(
        text = title,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(start = 16.dp, top = 28.dp, bottom = 8.dp)
            .semantics { heading() },
    )
    RowGroup {
        plugins.forEachIndexed { index, plugin ->
            if (index > 0) HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { action(plugin) }
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(plugin.displayName, Modifier.weight(1f), fontSize = 15.sp)
                Icon(
                    painterResource(R.drawable.riu_chevron), contentDescription = null,
                    modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

@KdeThemePreviews
@Composable
private fun PluginsScreenPreview() {
    KdeTheme(context = LocalContext.current) {
        PluginsScreen(
            laptop = LaptopState("rog", Route.WIFI, 84, false, 61, NowPlaying("Weightless", "Marconi Union", true)),
            actions = listOf(
                DeviceAction("Touchpad", R.drawable.riu_touchpad, main = true) {},
                DeviceAction("Send files", R.drawable.riu_send, main = true) {},
                DeviceAction("Commands", R.drawable.riu_commands, reading = "4") {},
                DeviceAction("Fingerprint approval", R.drawable.riu_finger, reading = "Ready") {},
            ),
            pluginsNeedPermissions = emptyList(),
            pluginsNeedOptionalPermissions = emptyList(),
            onOpenMedia = {}, onPlayPause = {}, actionNeedPermissions = {}, actionNeedOptionalPermissions = {},
        )
    }
}
