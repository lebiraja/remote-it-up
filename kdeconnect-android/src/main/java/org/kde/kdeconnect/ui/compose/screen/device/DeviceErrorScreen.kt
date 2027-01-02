/*
 * SPDX-FileCopyrightText: 2026 Saul Cintero Chocarro <scintero@gmail.com>
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.ui.compose.screen.device

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.kde.kdeconnect.ui.compose.KdeButton
import org.kde.kdeconnect.ui.compose.KdeTheme
import org.kde.kdeconnect.ui.compose.components.KdeBodyLargeText
import org.kde.kdeconnect.ui.compose.components.KdeThemePreviews
import org.kde.kdeconnect_tp.R
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import org.kde.kdeconnect.ui.compose.components.LinkScene
import org.kde.kdeconnect.ui.compose.components.Route

@Composable
fun DeviceErrorScreen(
    name: String,
    message: String,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onAway: (() -> Unit)? = null,
) {
    DeviceErrorScreenContent(
        name = name,
        message = message,
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        onAway = onAway,
    )
}

@Composable
private fun DeviceErrorScreenContent(
    name: String,
    message: String,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onAway: (() -> Unit)? = null,
) {
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(state = rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(Modifier.widthIn(max = 560.dp)) {
                LinkScene(name, Route.NONE, laptopCharge = null, laptopCharging = false, phoneCharge = null)
                KdeBodyLargeText(
                    text = message,
                    modifier = Modifier.padding(top = 24.dp)
                )
                if (onAway != null) {
                    KdeButton(
                        onClick = onAway,
                        text = stringResource(R.string.away_connect_from_anywhere),
                        modifier = Modifier.padding(top = 20.dp),
                    )
                }
            }
        }
    }
}

@KdeThemePreviews
@Composable
private fun DeviceErrorScreenPreview() {
    KdeTheme(context = LocalContext.current) {
        DeviceErrorScreenContent(
            name = "rog",
            message = stringResource(id = R.string.unreachable_description),
            isRefreshing = false,
            onRefresh = { /* Do nothing */ }
        )
    }
}
