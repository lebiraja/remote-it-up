/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.kde.kdeconnect.away.AwayState.Check
import org.kde.kdeconnect.away.AwayState.Laptop
import org.kde.kdeconnect.away.AwayState.Line
import org.kde.kdeconnect.away.AwayState.Place
import org.kde.kdeconnect.away.AwayState.Problem
import org.kde.kdeconnect.away.AwayState.Setup
import org.kde.kdeconnect.extensions.safeDrawingBottomPadding
import org.kde.kdeconnect.ui.compose.KdeButton
import org.kde.kdeconnect.ui.compose.KdeTextButton
import org.kde.kdeconnect.ui.compose.KdeTheme
import org.kde.kdeconnect.ui.compose.KdeTopAppBar
import org.kde.kdeconnect.ui.compose.PlexMono
import org.kde.kdeconnect.ui.compose.components.KdePortraitThemePreviews
import org.kde.kdeconnect.ui.compose.components.LinkScene
import org.kde.kdeconnect.ui.compose.components.Route
import org.kde.kdeconnect.ui.compose.components.SectionHeader
import org.kde.kdeconnect_tp.R

private val PageWidth = 560.dp

@Composable
fun AwayScreen(
    state: AwayState,
    actions: AwayActions,
    onBack: () -> Unit,
) {
    val activity = LocalContext.current.findActivity()
    val detailText = awayDetail(state).map { it.asString() }.joinToString(" \u00B7 ")
    val problemText = awayProblemText(state)?.asString()
    val mainButton = awayMainButton(state)
    val connecting = state.setup == Setup.READY &&
        (state.line == Line.CONNECTING || state.line == Line.WAITING_FOR_LAPTOP)

    Scaffold(
        topBar = {
            KdeTopAppBar(
                title = stringResource(R.string.away_title),
                subTitle = state.laptopName,
                navIconDescription = stringResource(androidx.appcompat.R.string.abc_action_bar_up_description),
                navIconOnClick = onBack,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    top = innerPadding.calculateTopPadding() + 8.dp,
                    bottom = maxOf(
                        innerPadding.calculateBottomPadding(),
                        safeDrawingBottomPadding().calculateBottomPadding(),
                    ) + 24.dp,
                    start = 20.dp,
                    end = 20.dp,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = PageWidth)) {
                LinkScene(
                    laptopName = state.laptopName,
                    route = linkRoute(state),
                    laptopCharge = state.laptop?.battery,
                    laptopCharging = state.laptop?.charging ?: false,
                    phoneCharge = null,
                )

                Text(
                    text = awayHeadline(state).asString(),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(top = 20.dp)
                        .semantics { heading() },
                )

                Text(
                    text = detailText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = PlexMono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )

                if (connecting) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 16.dp),
                    )
                }

                if (problemText != null) {
                    NoticeCard(
                        text = problemText,
                        isError = state.problem != null,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                } else if (state.setup == Setup.WAITING_FOR_CERTIFICATE) {
                    NoticeCard(
                        text = stringResource(R.string.away_waiting_cert_hint),
                        isError = false,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                }

                if (mainButton != null) {
                    val colors = if (mainButton == MainButton.HANG_UP) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    } else {
                        ButtonDefaults.buttonColors()
                    }
                    KdeButton(
                        onClick = {
                            when (mainButton) {
                                MainButton.SET_UP -> activity?.let(actions::setUp)
                                MainButton.CONNECT -> activity?.let(actions::connect)
                                MainButton.USE_FINGERPRINT -> activity?.let(actions::open)
                                MainButton.HANG_UP -> actions.hangUp()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 16.dp)
                            .heightIn(min = 48.dp),
                        colors = colors,
                        text = stringResource(mainButton.labelRes),
                    )
                }

                state.laptop?.let { laptop ->
                    LaptopSection(
                        laptop = laptop,
                        lastSeen = if (state.line != Line.CONNECTED) state.lastSeen else null,
                    )
                }

                ReadyToLeaveSection(
                    checks = state.checks,
                    onCheck = actions::check,
                )
            }
        }
    }
}

@Composable
private fun NoticeCard(text: String, isError: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
        border = BorderStroke(1.dp, if (isError) colors.error else colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isError) {
                Icon(
                    painter = painterResource(R.drawable.riu_warning),
                    contentDescription = stringResource(R.string.away_problem_cd),
                    tint = colors.error,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
            )
        }
    }
}

@Composable
private fun LaptopSection(laptop: Laptop, lastSeen: Long?) {
    SectionHeader(title = stringResource(R.string.away_section_laptop))
    if (lastSeen != null) {
        Text(
            text = awayLaptopAsOfText(lastSeen).asString(),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = PlexMono,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    InfoCard(Modifier.padding(top = 8.dp)) {
        InfoRow(R.drawable.riu_power, awayLaptopPowerText(laptop).asString())
        RowDivider()
        InfoRow(R.drawable.riu_lock, awayLaptopLockText(laptop).asString())
        RowDivider()
        InfoRow(R.drawable.riu_laptop, awayLaptopLidText(laptop).asString())
    }
}

@Composable
private fun ReadyToLeaveSection(checks: List<Check>?, onCheck: () -> Unit) {
    SectionHeader(title = stringResource(R.string.away_section_ready_to_leave))
    when {
        checks == null || checks.isEmpty() -> {
            Text(
                text = stringResource(R.string.away_checks_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        else -> {
            InfoCard(Modifier.padding(top = 8.dp)) {
                checks.forEachIndexed { index, check ->
                    if (index > 0) RowDivider()
                    CheckRow(check)
                }
            }
        }
    }
    KdeTextButton(
        onClick = onCheck,
        modifier = Modifier
            .padding(top = 8.dp)
            .heightIn(min = 48.dp),
        text = stringResource(if (checks == null) R.string.away_checks_run else R.string.away_checks_rerun),
    )
}

@Composable
private fun InfoCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        content()
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 52.dp),
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

@Composable
private fun InfoRow(@DrawableRes icon: Int, text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun CheckRow(check: Check) {
    val colors = MaterialTheme.colorScheme
    val loadingCd = stringResource(R.string.away_check_loading_cd)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when (check.ok) {
            true -> Icon(
                painter = painterResource(R.drawable.riu_check),
                contentDescription = stringResource(R.string.away_check_ok_cd),
                tint = colors.primary,
                modifier = Modifier.size(20.dp),
            )
            false -> Icon(
                painter = painterResource(R.drawable.riu_warning),
                contentDescription = stringResource(R.string.away_check_warn_cd),
                tint = colors.error,
                modifier = Modifier.size(20.dp),
            )
            null -> CircularProgressIndicator(
                modifier = Modifier
                    .size(20.dp)
                    .semantics { contentDescription = loadingCd },
                strokeWidth = 2.dp,
            )
        }
        Text(
            text = awayCheckText(check).asString(),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun UiText.asString(): String = stringResource(resId, *args.toTypedArray())

private fun linkRoute(state: AwayState): Route = when {
    state.setup == Setup.READY && state.line == Line.CONNECTED -> when (state.place) {
        Place.DESK -> Route.BLUETOOTH
        Place.SAME_NETWORK -> Route.WIFI
        Place.AWAY -> Route.AWAY
        Place.NOWHERE -> Route.NONE
    }
    state.problem == null && state.goodbye == null && state.place == Place.DESK -> Route.BLUETOOTH
    state.problem == null && state.goodbye == null && state.place == Place.SAME_NETWORK -> Route.WIFI
    else -> Route.NONE
}

private tailrec fun Context.findActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun previewActions(state: AwayState): AwayActions = object : AwayActions {
    override val state: StateFlow<AwayState> = MutableStateFlow(state)
    override fun setUp(activity: FragmentActivity) = Unit
    override fun connect(activity: FragmentActivity) = Unit
    override fun open(activity: FragmentActivity) = Unit
    override fun hangUp() = Unit
    override fun check() = Unit
}

@Composable
private fun PreviewAway(state: AwayState) {
    KdeTheme(LocalContext.current) {
        AwayScreen(state = state, actions = previewActions(state), onBack = {})
    }
}

@KdePortraitThemePreviews
@Composable
private fun AwayNotSetUpPreview() {
    PreviewAway(AwayState("rog", setup = Setup.NONE, place = Place.DESK))
}

@KdePortraitThemePreviews
@Composable
private fun AwayWaitingForCertPreview() {
    PreviewAway(AwayState("rog", setup = Setup.WAITING_FOR_CERTIFICATE, place = Place.DESK))
}

@KdePortraitThemePreviews
@Composable
private fun AwayIdlePreview() {
    PreviewAway(
        AwayState(
            laptopName = "rog",
            setup = Setup.READY,
            place = Place.AWAY,
            line = Line.IDLE,
            lastSeen = System.currentTimeMillis() - 600_000L,
        ),
    )
}

@KdePortraitThemePreviews
@Composable
private fun AwayConnectingPreview() {
    PreviewAway(
        AwayState(
            laptopName = "rog",
            setup = Setup.READY,
            place = Place.AWAY,
            line = Line.CONNECTING,
        ),
    )
}

@KdePortraitThemePreviews
@Composable
private fun AwayConnectedNotOpenPreview() {
    PreviewAway(
        AwayState(
            laptopName = "rog",
            setup = Setup.READY,
            place = Place.AWAY,
            line = Line.CONNECTED,
            open = false,
            delayMs = 42,
            bytes = 120_000L,
        ),
    )
}

@KdePortraitThemePreviews
@Composable
private fun AwayConnectedOpenPreview() {
    PreviewAway(
        AwayState(
            laptopName = "rog",
            setup = Setup.READY,
            place = Place.AWAY,
            line = Line.CONNECTED,
            open = true,
            delayMs = 38,
            bytes = 4_200_000L,
            laptop = Laptop(battery = 84, charging = true, locked = false, lidClosed = false),
        ),
    )
}

@KdePortraitThemePreviews
@Composable
private fun AwayLaptopAsleepPreview() {
    PreviewAway(
        AwayState(
            laptopName = "rog",
            setup = Setup.READY,
            place = Place.AWAY,
            line = Line.IDLE,
            problem = Problem.LAPTOP_SILENT,
            goodbye = "sleep",
            lastSeen = System.currentTimeMillis() - 900_000L,
            laptop = Laptop(battery = 62, charging = false, locked = true, lidClosed = true),
        ),
    )
}

@KdePortraitThemePreviews
@Composable
private fun AwayDailyLimitPreview() {
    PreviewAway(
        AwayState(
            laptopName = "rog",
            setup = Setup.READY,
            place = Place.AWAY,
            line = Line.IDLE,
            problem = Problem.DAILY_LIMIT,
            lastSeen = System.currentTimeMillis() - 120_000L,
        ),
    )
}

@KdePortraitThemePreviews
@Composable
private fun AwayChecksFailurePreview() {
    PreviewAway(
        AwayState(
            laptopName = "rog",
            setup = Setup.READY,
            place = Place.DESK,
            line = Line.IDLE,
            laptop = Laptop(battery = 91, charging = false, locked = false, lidClosed = false),
            checks = listOf(
                Check(Check.Id.AWAY_ON, true),
                Check(Check.Id.SEATED, true),
                Check(Check.Id.CHARGING, false),
                Check(Check.Id.LID_OPEN, true),
                Check(Check.Id.NOT_ON_HOTSPOT, true),
                Check(Check.Id.NO_RESTART_WAITING, null),
                Check(Check.Id.SCREEN_ALLOWED, true),
            ),
        ),
    )
}

@Preview(
    name = "Font 200% - Dark",
    showBackground = true,
    fontScale = 2f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun AwayLargeFontPreview() {
    PreviewAway(
        AwayState(
            laptopName = "rog",
            setup = Setup.READY,
            place = Place.AWAY,
            line = Line.CONNECTED,
            open = false,
            delayMs = 42,
            bytes = 1_500_000L,
            laptop = Laptop(battery = 62, charging = false, locked = true, lidClosed = true),
            checks = listOf(
                Check(Check.Id.AWAY_ON, true),
                Check(Check.Id.CHARGING, false),
            ),
        ),
    )
}
