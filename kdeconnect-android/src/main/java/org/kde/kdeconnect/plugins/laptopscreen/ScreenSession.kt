/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Why there is no picture, and what helps. [code] is what the laptop calls it. */
enum class Ending(val code: String, val help: Help = Help.RETRY) {
    CLOSED("closed", Help.CLOSE),
    STOPPED("stopped"),
    NOT_GNOME("not-gnome", Help.CLOSE),
    MISSING("missing"),
    LOCKED("locked", Help.UNLOCK),
    BUSY("busy"),
    GNOME_SHARING("gnome-sharing"),
    MIRRORING("mirroring"),
    NO_WIFI("no-wifi"),
    DECLINED("declined"),
    BAD_SIGNATURE("bad-signature"),
    NO_FINGERPRINT("no-fingerprint", Help.CLOSE),
    CANCELLED("cancelled"),
    PORT("port"),
    SERVER_FAILED("server-failed"),
    WRONG_LAPTOP("cert-mismatch", Help.CLOSE),
    NO_PICTURE("no-picture"),
    NO_ANSWER("no-answer"),
    SLEEP("sleep", Help.CLOSE),
    LOST("lost");

    enum class Help { RETRY, UNLOCK, CLOSE }

    companion object {
        fun of(code: String) = entries.find { it.code == code } ?: SERVER_FAILED
    }
}

/**
 * One visit to the laptop's screen, from the first question to the end. Everything here runs on the
 * main thread: the callers see to that.
 */
class ScreenSession(private val laptop: Laptop, private val after: (ms: Long, action: () -> Unit) -> (() -> Unit)) {
    /** Where the phone may connect to. It comes over the paired link. */
    class Door(val port: Int, val user: String, val password: String, val fingerprint: String)

    interface Laptop {
        fun send(vararg body: Pair<String, String>)

        /** Starts to connect and returns at once. Null if there is no Wi-Fi link. */
        fun connect(door: Door, events: Events): Connection?
    }

    interface Connection : LaptopInput {
        /** Whether the laptop should send a picture. */
        fun watch(on: Boolean)
        fun close()
    }

    /** What happens to a connection */
    interface Events {
        fun onPicture()
        fun onEnd(why: Ending)
    }

    sealed interface State {
        data object Asking : State
        class Fingerprint(val challenge: ByteArray) : State

        /** The laptop asks the person in front of it, the first time. */
        data object Question : State
        data object Connecting : State
        data object Live : State

        /** The connection dropped. The last picture stays while we try to get back. */
        data object Returning : State

        /** The laptop was locked and its unlock question is on the way to this phone. */
        data object Unlocking : State
        data class Ended(val why: Ending) : State
    }

    private val _state = MutableStateFlow<State>(State.Ended(Ending.CLOSED))
    val state: StateFlow<State> = _state
    private val _connection = MutableStateFlow<Connection?>(null)
    val connection: StateFlow<Connection?> = _connection

    /** Whether there was a picture yet, so whether there is one to look at while getting back */
    var wasLive = false
        private set
    private var isWatched = true
    private var id = ""
    private var key = ""
    private var returns = 0
    private var stopTimer: () -> Unit = {}
    private var stopRetry: () -> Unit = {}
    private var stopAbsence: () -> Unit = {}

    val isOver get() = _state.value is State.Ended

    private fun enter(state: State, limitMs: Long, otherwise: Ending) {
        stopTimer()
        _state.value = state
        stopTimer = after(limitMs) { end(otherwise, tell = true) }
    }

    /** [publicKey] is the one that will sign, in base64. */
    fun start(publicKey: String) {
        if (!isOver) return
        key = publicKey
        id = ""
        returns = 0
        wasLive = false
        enter(State.Asking, ANSWER_MS, Ending.NO_ANSWER)
        laptop.send("action" to "start", "key" to publicKey)
    }

    fun sign(signature: String) {
        if (_state.value !is State.Fingerprint) return
        enter(State.Connecting, SERVER_MS, Ending.NO_ANSWER)
        laptop.send("action" to "sign", "signature" to signature)
    }

    /** The person went away, or something on this phone is in the way. */
    fun stop(why: Ending = Ending.CLOSED) = end(why, tell = true)

    /** It could not even start. */
    fun cannotStart(why: Ending) {
        if (isOver) _state.value = State.Ended(why)
    }

    fun unlock() {
        if ((_state.value as? State.Ended)?.why != Ending.LOCKED) return
        enter(State.Unlocking, UNLOCK_MS, Ending.LOCKED)
        laptop.send("action" to "unlock")
    }

    fun onPacket(state: String, field: (String) -> String) {
        val now = _state.value
        when (state) {
            "challenge" -> if (now is State.Asking) {
                enter(State.Fingerprint(field("challenge").decodeBase64()), FINGERPRINT_MS, Ending.CANCELLED)
            }
            "question" -> if (now is State.Connecting) enter(State.Question, QUESTION_MS, Ending.DECLINED)
            "open" -> if (now is State.Connecting || now is State.Question || now is State.Live || now is State.Returning) {
                id = field("session")
                connect(Door(field("port").toIntOrNull() ?: 0, field("user"), field("password"), field("fingerprint")))
            }
            "unlocked" -> if (now is State.Unlocking) {
                end(Ending.LOCKED, tell = false)
                start(key)
            }
            // "stopped" right after asking is the answer to the stop before it
            "ended" -> if (!isOver && now !is State.Unlocking && !(now is State.Asking && field("reason") == Ending.STOPPED.code)) end(Ending.of(field("reason")), tell = false)
        }
    }

    private fun connect(door: Door) {
        drop()
        if (_state.value !is State.Returning) enter(State.Connecting, PICTURE_MS, Ending.NO_PICTURE)
        var mine: Connection? = null
        mine = laptop.connect(door, object : Events {
            override fun onPicture() {
                if (mine == null || _connection.value !== mine) return // from a connection that was replaced
                stopTimer()
                stopRetry()
                returns = 0
                wasLive = true
                _state.value = State.Live
            }

            override fun onEnd(why: Ending) {
                if (mine == null || _connection.value !== mine) return
                if (why == Ending.LOST) comeBack() else end(why, tell = true)
            }
        })
        _connection.value = mine
        if (!isWatched) mine?.watch(false)
        if (mine == null) end(Ending.NO_WIFI, tell = true)
    }

    private fun comeBack() {
        drop()
        if (_state.value !is State.Returning) enter(State.Returning, RETURN_MS, Ending.LOST)
        if (++returns > MAX_RETURNS) end(Ending.LOST, tell = true) else askToReturn(if (returns == 1) 0 else RETRY_MS)
    }

    /** The packet itself may get lost with the connection, so it is repeated until the gate is open. */
    private fun askToReturn(wait: Long) {
        stopRetry()
        stopRetry = after(wait) {
            if (_state.value is State.Returning && _connection.value == null) {
                laptop.send("action" to "reconnect", "session" to id)
                askToReturn(RETRY_MS)
            }
        }
    }

    /** The link to the laptop is back, maybe on another address. */
    fun onLinked() {
        if (_state.value is State.Returning && _connection.value == null) askToReturn(0)
    }

    /** Another app is in front. Nothing is sent meanwhile, and after a minute it is over. */
    fun background() {
        isWatched = false
        _connection.value?.watch(false)
        stopAbsence()
        stopAbsence = after(ABSENT_MS) { end(Ending.CLOSED, tell = true) }
    }

    fun foreground() {
        stopAbsence()
        isWatched = true
        _connection.value?.watch(true)
    }

    private fun drop() {
        val old = _connection.value
        _connection.value = null
        old?.close()
    }

    private fun end(why: Ending, tell: Boolean) {
        if (isOver) return
        stopTimer()
        stopRetry()
        stopAbsence()
        _state.value = State.Ended(why)
        drop()
        if (tell) laptop.send("action" to "stop")
    }

    companion object {
        private const val ANSWER_MS = 6_000L
        private const val FINGERPRINT_MS = 30_000L // as long as the challenge is good for
        private const val SERVER_MS = 12_000L
        private const val QUESTION_MS = 65_000L
        private const val PICTURE_MS = 10_000L
        private const val RETURN_MS = 20_000L
        private const val RETRY_MS = 2_000L
        private const val UNLOCK_MS = 60_000L
        private const val ABSENT_MS = 60_000L
        private const val MAX_RETURNS = 5
    }
}

private fun String.decodeBase64(): ByteArray = try {
    java.util.Base64.getDecoder().decode(this)
} catch (_: IllegalArgumentException) {
    ByteArray(0)
}
