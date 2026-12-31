/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Keys that phone keyboards do not have, with the scancodes that every PC keyboard sends */
enum class Key(val label: String, val scancode: Int) {
    ESC("Esc", 0x01), TAB("Tab", 0x0F),
    LEFT("←", 0x14B), UP("↑", 0x148), DOWN("↓", 0x150), RIGHT("→", 0x14D),
    ENTER("Enter", 0x1C), BACKSPACE("Backspace", 0x0E), DELETE("Del", 0x153),
    HOME("Home", 0x147), END("End", 0x14F), PAGE_UP("PgUp", 0x149), PAGE_DOWN("PgDn", 0x151),
    F1("F1", 0x3B), F2("F2", 0x3C), F3("F3", 0x3D), F4("F4", 0x3E), F5("F5", 0x3F), F6("F6", 0x40),
    F7("F7", 0x41), F8("F8", 0x42), F9("F9", 0x43), F10("F10", 0x44), F11("F11", 0x57), F12("F12", 0x58),
}

enum class Modifier(val label: String, val scancode: Int) {
    CTRL("Ctrl", 0x1D), ALT("Alt", 0x38), SHIFT("Shift", 0x2A), SUPER("Super", 0x15B)
}

/**
 * Types on the laptop. Modifiers stick until the next key. They are pressed and released together
 * with it, so that a lost connection cannot leave one held.
 */
class Typing(private val out: LaptopInput) {
    private val _stuck = MutableStateFlow(emptySet<Modifier>())
    val stuck: StateFlow<Set<Modifier>> = _stuck

    /** The first tap sticks. The second is the key alone, eg. Super for the overview. */
    fun tap(modifier: Modifier) {
        if (modifier in _stuck.value) {
            press(modifier.scancode, _stuck.value - modifier)
        } else {
            _stuck.value += modifier
        }
    }

    fun tap(key: Key, extra: Set<Modifier> = emptySet()) = press(key.scancode, _stuck.value + extra)

    fun text(text: CharSequence, extra: Set<Modifier> = emptySet()) = text.forEach { char ->
        val modifiers = _stuck.value + extra
        val key = SCANCODES[char.lowercaseChar()] ?: SCANCODES[SHIFTED[char]]
        when {
            char == '\n' -> tap(Key.ENTER)
            char == '\t' -> tap(Key.TAB)
            char.isSurrogate() -> Unit // the server takes characters one by one, so emoji cannot get through
            modifiers.isEmpty() || key == null -> {
                out.unicode(char, true)
                out.unicode(char, false)
                _stuck.value = emptySet()
            }
            // A shortcut needs the key itself, not the character
            else -> press(key, if (char.isUpperCase() || char in SHIFTED) modifiers + Modifier.SHIFT else modifiers)
        }
    }

    /** Replaces [old], which was typed before, by [new]. Keyboards do that while they compose a word. */
    fun replace(old: CharSequence, new: CharSequence) {
        val before = old.filterNot(Char::isSurrogate) // was never typed, see text()
        val same = before.commonPrefixWith(new).length
        repeat(before.length - same) { tap(Key.BACKSPACE) }
        text(new.subSequence(same, new.length))
    }

    fun clear() {
        _stuck.value = emptySet()
    }

    private fun press(scancode: Int, modifiers: Set<Modifier>) {
        modifiers.forEach { out.key(it.scancode, true) }
        out.key(scancode, true)
        out.key(scancode, false)
        modifiers.reversed().forEach { out.key(it.scancode, false) }
        _stuck.value = emptySet()
    }

    private companion object {
        /** US layout, for shortcuts only */
        val SCANCODES: Map<Char?, Int> = buildMap {
            listOf("1234567890-=" to 0x02, "qwertyuiop[]" to 0x10, "asdfghjkl;'`" to 0x1E, "\\zxcvbnm,./" to 0x2B)
                .forEach { (row, first) -> row.forEachIndexed { i, char -> put(char, first + i) } }
            put(' ', 0x39)
        }
        val SHIFTED: Map<Char, Char> = "!@#$%^&*()_+{}:\"~|<>?".zip("1234567890-=[];'`\\,./").toMap()
    }
}
