/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import android.content.Context
import androidx.annotation.StringRes
import org.kde.kdeconnect.away.AwayState.Check
import org.kde.kdeconnect.away.AwayState.Laptop
import org.kde.kdeconnect.away.AwayState.Line
import org.kde.kdeconnect.away.AwayState.Place
import org.kde.kdeconnect.away.AwayState.Problem
import org.kde.kdeconnect.away.AwayState.Setup
import org.kde.kdeconnect_tp.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TimeOnlyFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
private val DateTimeFormatterShort = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.US)
private const val BYTES_PER_MB = 1_000_000.0

data class UiText(@param:StringRes val resId: Int, val args: List<Any> = emptyList()) {
    fun format(context: Context): String = context.getString(resId, *args.toTypedArray())
}

enum class MainButton(@param:StringRes val labelRes: Int) {
    SET_UP(R.string.away_action_set_up),
    CONNECT(R.string.away_action_connect),
    USE_FINGERPRINT(R.string.away_action_use_fingerprint),
    HANG_UP(R.string.away_action_hang_up),
}

fun awayMainButton(state: AwayState): MainButton? = when (state.setup) {
    Setup.NONE -> MainButton.SET_UP
    Setup.WAITING_FOR_CERTIFICATE -> null
    Setup.READY -> when (state.line) {
        Line.IDLE -> if (state.problem == Problem.NOT_ALLOWED || state.problem == Problem.KEY_LOST) {
            MainButton.SET_UP
        } else {
            MainButton.CONNECT
        }
        Line.CONNECTING, Line.WAITING_FOR_LAPTOP -> MainButton.HANG_UP
        Line.CONNECTED -> if (state.open) MainButton.HANG_UP else MainButton.USE_FINGERPRINT
    }
}

fun awayPlaceText(place: Place): UiText = when (place) {
    Place.DESK -> UiText(R.string.away_place_desk)
    Place.SAME_NETWORK -> UiText(R.string.away_place_same_network)
    Place.AWAY -> UiText(R.string.away_place_away)
    Place.NOWHERE -> UiText(R.string.away_place_nowhere)
}

fun awayHeadline(state: AwayState): UiText = when (state.setup) {
    Setup.NONE -> UiText(R.string.away_headline_not_set_up, listOf(state.laptopName))
    Setup.WAITING_FOR_CERTIFICATE -> UiText(R.string.away_headline_waiting_for_cert)
    Setup.READY -> when (state.line) {
        Line.CONNECTING -> UiText(R.string.away_headline_connecting, listOf(state.laptopName))
        Line.WAITING_FOR_LAPTOP -> UiText(R.string.away_headline_waiting_for_laptop, listOf(state.laptopName))
        Line.CONNECTED -> when {
            state.open -> UiText(R.string.away_headline_connected_open, listOf(state.laptopName))
            state.problem == Problem.FINGERPRINT_FAILED -> UiText(R.string.away_headline_fingerprint_failed)
            else -> UiText(R.string.away_headline_connected_locked, listOf(state.laptopName))
        }
        Line.IDLE -> when {
            state.problem != null -> problemHeadline(state.problem, state.laptopName, state.goodbye)
            state.goodbye != null -> goodbyeHeadline(state.goodbye, state.laptopName)
            else -> when (state.place) {
                Place.DESK -> UiText(R.string.away_headline_idle_desk, listOf(state.laptopName))
                Place.SAME_NETWORK -> UiText(R.string.away_headline_idle_same_network, listOf(state.laptopName))
                Place.AWAY -> UiText(R.string.away_headline_idle_away, listOf(state.laptopName))
                Place.NOWHERE -> UiText(R.string.away_headline_idle_nowhere, listOf(state.laptopName))
            }
        }
    }
}

fun awayDetail(
    state: AwayState,
    nowMs: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): List<UiText> = when (state.setup) {
    Setup.NONE -> buildList {
        add(awayPlaceText(state.place))
        if (state.place != Place.DESK && state.place != Place.SAME_NETWORK) {
            add(UiText(R.string.away_detail_near_to_set_up, listOf(state.laptopName)))
        }
    }
    Setup.WAITING_FOR_CERTIFICATE -> buildList {
        add(UiText(R.string.away_detail_cert_on_laptop, listOf(state.laptopName)))
        state.lastSeen?.let { add(UiText(R.string.away_detail_last_seen, listOf(formatWhen(it, nowMs, zoneId)))) }
    }
    Setup.READY -> when (state.line) {
        Line.CONNECTED -> buildList {
            add(awayPlaceText(state.place))
            state.delayMs?.let { add(UiText(R.string.away_detail_delay_ms, listOf(it))) }
            add(UiText(R.string.away_detail_data_mb, listOf(state.bytes / BYTES_PER_MB)))
        }
        Line.CONNECTING -> buildList {
            add(awayPlaceText(if (state.place == Place.NOWHERE) Place.AWAY else state.place))
            state.lastSeen?.let { add(UiText(R.string.away_detail_last_seen, listOf(formatWhen(it, nowMs, zoneId)))) }
        }
        Line.WAITING_FOR_LAPTOP -> buildList {
            add(awayPlaceText(Place.AWAY))
            sinceWhenText(state, nowMs, zoneId)?.let(::add)
        }
        Line.IDLE -> buildList {
            val since = sinceWhenText(state, nowMs, zoneId)
            if (state.place != Place.NOWHERE || since == null) {
                add(awayPlaceText(state.place))
            }
            since?.let(::add)
            if (state.bytes > 0L) {
                add(UiText(R.string.away_detail_data_mb, listOf(state.bytes / BYTES_PER_MB)))
            }
        }
    }
}

fun awayProblemText(state: AwayState): UiText? {
    if (state.setup != Setup.READY) return null
    state.problem?.let { return awayProblemText(it, state.laptopName, state.goodbye) }
    if (state.line == Line.IDLE) {
        state.goodbye?.let { return goodbyeDetailText(it, state.laptopName) }
    }
    return null
}

fun awayProblemText(problem: Problem, laptopName: String, goodbye: String? = null): UiText = when (problem) {
    Problem.NO_INTERNET -> UiText(R.string.away_problem_no_internet)
    Problem.NOT_ALLOWED -> UiText(R.string.away_problem_not_allowed, listOf(laptopName))
    Problem.DAILY_LIMIT -> UiText(R.string.away_problem_daily_limit)
    Problem.RELAY_SILENT -> UiText(R.string.away_problem_relay_silent)
    Problem.LAPTOP_SILENT -> if (goodbye != null) {
        goodbyeDetailText(goodbye, laptopName)
    } else {
        UiText(R.string.away_problem_laptop_silent, listOf(laptopName))
    }
    Problem.WRONG_DEVICE -> UiText(R.string.away_problem_wrong_device, listOf(laptopName))
    Problem.FINGERPRINT_FAILED -> UiText(R.string.away_problem_fingerprint_failed, listOf(laptopName))
    Problem.KEY_LOST -> UiText(R.string.away_problem_key_lost, listOf(laptopName))
}

fun awayCheckText(check: Check): UiText = if (check.ok == false) {
    when (check.id) {
        Check.Id.AWAY_ON -> UiText(R.string.away_check_away_on_warn)
        Check.Id.SEATED -> UiText(R.string.away_check_seated_warn)
        Check.Id.CHARGING -> UiText(R.string.away_check_charging_warn)
        Check.Id.LID_OPEN -> UiText(R.string.away_check_lid_open_warn)
        Check.Id.NOT_ON_HOTSPOT -> UiText(R.string.away_check_not_on_hotspot_warn)
        Check.Id.NO_RESTART_WAITING -> UiText(R.string.away_check_no_restart_waiting_warn)
        Check.Id.SCREEN_ALLOWED -> UiText(R.string.away_check_screen_allowed_warn)
    }
} else {
    when (check.id) {
        Check.Id.AWAY_ON -> UiText(R.string.away_check_away_on_ok)
        Check.Id.SEATED -> UiText(R.string.away_check_seated_ok)
        Check.Id.CHARGING -> UiText(R.string.away_check_charging_ok)
        Check.Id.LID_OPEN -> UiText(R.string.away_check_lid_open_ok)
        Check.Id.NOT_ON_HOTSPOT -> UiText(R.string.away_check_not_on_hotspot_ok)
        Check.Id.NO_RESTART_WAITING -> UiText(R.string.away_check_no_restart_waiting_ok)
        Check.Id.SCREEN_ALLOWED -> UiText(R.string.away_check_screen_allowed_ok)
    }
}

fun awayLaptopPowerText(laptop: Laptop): UiText = when {
    laptop.battery != null && laptop.charging -> UiText(R.string.away_laptop_charging_pct, listOf(laptop.battery))
    laptop.battery != null -> UiText(R.string.away_laptop_battery_pct, listOf(laptop.battery))
    laptop.charging -> UiText(R.string.away_laptop_charging)
    else -> UiText(R.string.away_laptop_on_battery)
}

fun awayLaptopLockText(laptop: Laptop): UiText =
    UiText(if (laptop.locked) R.string.away_laptop_locked else R.string.away_laptop_unlocked)

fun awayLaptopLidText(laptop: Laptop): UiText =
    UiText(if (laptop.lidClosed) R.string.away_laptop_lid_closed else R.string.away_laptop_lid_open)

fun awayLaptopAsOfText(
    lastSeen: Long,
    nowMs: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): UiText = UiText(R.string.away_laptop_as_of, listOf(formatWhen(lastSeen, nowMs, zoneId)))

fun formatWhen(
    epochMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    val whenZoned = Instant.ofEpochMilli(epochMs).atZone(zoneId)
    val nowZoned = Instant.ofEpochMilli(nowMs).atZone(zoneId)
    val formatter = if (whenZoned.toLocalDate() == nowZoned.toLocalDate()) {
        TimeOnlyFormatter
    } else {
        DateTimeFormatterShort
    }
    return formatter.format(whenZoned)
}

private fun problemHeadline(problem: Problem, laptopName: String, goodbye: String?): UiText = when (problem) {
    Problem.NO_INTERNET -> UiText(R.string.away_headline_no_internet)
    Problem.NOT_ALLOWED -> UiText(R.string.away_headline_not_allowed)
    Problem.DAILY_LIMIT -> UiText(R.string.away_headline_daily_limit)
    Problem.RELAY_SILENT -> UiText(R.string.away_headline_relay_silent)
    Problem.LAPTOP_SILENT -> if (goodbye != null) {
        goodbyeHeadline(goodbye, laptopName)
    } else {
        UiText(R.string.away_headline_laptop_silent, listOf(laptopName))
    }
    Problem.WRONG_DEVICE -> UiText(R.string.away_headline_wrong_device, listOf(laptopName))
    Problem.FINGERPRINT_FAILED -> UiText(R.string.away_headline_fingerprint_failed)
    Problem.KEY_LOST -> UiText(R.string.away_headline_key_lost)
}

private fun goodbyeHeadline(goodbye: String, laptopName: String): UiText = when (goodbye) {
    "sleep", "battery" -> UiText(
        if (goodbye == "battery") R.string.away_headline_goodbye_battery else R.string.away_headline_goodbye_sleep,
        listOf(laptopName),
    )
    "shutdown" -> UiText(R.string.away_headline_goodbye_shutdown, listOf(laptopName))
    "off" -> UiText(R.string.away_headline_goodbye_off, listOf(laptopName))
    "near" -> UiText(R.string.away_headline_goodbye_near, listOf(laptopName))
    else -> UiText(R.string.away_headline_goodbye_other, listOf(laptopName))
}

private fun goodbyeDetailText(goodbye: String, laptopName: String): UiText = when (goodbye) {
    "sleep" -> UiText(R.string.away_goodbye_sleep, listOf(laptopName))
    "shutdown" -> UiText(R.string.away_goodbye_shutdown, listOf(laptopName))
    "battery" -> UiText(R.string.away_goodbye_battery, listOf(laptopName))
    "off" -> UiText(R.string.away_goodbye_off, listOf(laptopName))
    "near" -> UiText(R.string.away_goodbye_near, listOf(laptopName))
    else -> UiText(R.string.away_goodbye_other, listOf(laptopName, goodbye))
}

private fun sinceWhenText(state: AwayState, nowMs: Long, zoneId: ZoneId): UiText? {
    val lastSeen = state.lastSeen ?: return null
    val formatted = formatWhen(lastSeen, nowMs, zoneId)
    return when {
        state.goodbye == "sleep" || state.goodbye == "battery" -> UiText(R.string.away_detail_asleep_since, listOf(formatted))
        state.goodbye == "shutdown" -> UiText(R.string.away_detail_shutdown_at, listOf(formatted))
        state.place == Place.NOWHERE && state.problem == null -> UiText(R.string.away_detail_no_word_since, listOf(formatted))
        else -> UiText(R.string.away_detail_last_seen, listOf(formatted))
    }
}
