/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import org.junit.Assert.assertEquals
import org.junit.Test

class TypingTest {
    private val laptop = FakeLaptop()
    private val typing = Typing(laptop)

    @Test
    fun plainTextIsSentAsCharacters() {
        typing.text("aß@")
        assertEquals(listOf("'a'", "'ß'", "'@'"), laptop.take())
        typing.text("\n\t")
        assertEquals(listOf("+1c", "-1c", "+f", "-f"), laptop.take())
        typing.text("\uD83D\uDE00") // cannot be typed, and must not become something else
        assertEquals(emptyList<String>(), laptop.take())
    }

    @Test
    fun modifiersStickForOneKey() {
        typing.tap(Modifier.CTRL)
        assertEquals(emptyList<String>(), laptop.take()) // nothing is held while waiting
        typing.text("c")
        assertEquals(listOf("+1d", "+2e", "-2e", "-1d"), laptop.take())
        typing.text("c")
        assertEquals(listOf("'c'"), laptop.take())
    }

    @Test
    fun modifiersAddUp() {
        typing.tap(Modifier.CTRL)
        typing.tap(Modifier.ALT)
        typing.tap(Key.DELETE)
        assertEquals(listOf("+1d", "+38", "+153", "-153", "-38", "-1d"), laptop.take())
        typing.tap(Modifier.CTRL)
        typing.text("C") // a capital needs Shift as well
        assertEquals(listOf("+1d", "+2a", "+2e", "-2e", "-2a", "-1d"), laptop.take())
        typing.tap(Modifier.CTRL)
        typing.text("+")
        assertEquals(listOf("+1d", "+2a", "+d", "-d", "-2a", "-1d"), laptop.take())
    }

    @Test
    fun aModifierTappedTwiceIsAKey() {
        typing.tap(Modifier.SUPER)
        typing.tap(Modifier.SUPER)
        assertEquals(listOf("+15b", "-15b"), laptop.take())
        assertEquals(emptySet<Modifier>(), typing.stuck.value)
    }

    @Test
    fun correctionsWhileComposing() {
        typing.replace("", "hel")
        typing.replace("hel", "hello")
        assertEquals("'h''e''l''l''o'", laptop.take().joinToString(""))
        typing.replace("hello", "help ")
        assertEquals("+e -e +e -e 'p' ' '", laptop.take().joinToString(" "))
        typing.replace("a\uD83D\uDE00", "ab")
        assertEquals("'b'", laptop.take().joinToString(" ")) // the emoji never got there
        typing.replace("same", "same")
        assertEquals(emptyList<String>(), laptop.take())
    }

    @Test
    fun everyKeyThatIsPressedIsReleased() {
        Modifier.entries.forEach(typing::tap)
        Key.entries.forEach { typing.tap(it) }
        ("!@#$%^&*()_+{}:\"~|<>?`-=[]\\;',./ 0123456789").forEach {
            typing.tap(Modifier.CTRL)
            typing.text(it.toString())
        }
        val held = mutableSetOf<String>()
        laptop.take().filter { it[0] != '\'' }.forEach { if (it[0] == '+') held += it.drop(1) else held -= it.drop(1) }
        assertEquals(emptySet<String>(), held)
    }
}
