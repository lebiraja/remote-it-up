/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.power

import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.MockContext
import org.kde.kdeconnect.NetworkPacket

class PowerPluginTest {
    private val sent = mutableListOf<NetworkPacket>()
    private val plugin = PowerPlugin().also {
        val device = mockk<Device> { every { sendPacket(any()) } answers { sent += arg<NetworkPacket>(0) } }
        it.setContext(MockContext.create(), device)
    }

    @Test
    fun asksForExactlyWhatWasChosen() {
        PowerPlugin.Action.entries.forEach(plugin::request)
        assertEquals(listOf("lock", "sleep", "restart", "shutdown"), sent.map { it.getString("action") })
        assertTrue(sent.all { it.type == "kdeconnect.remoteitup.power.request" })
    }

    @Test
    fun ignoresOtherPacketsAndUnknownActions() {
        assertFalse(plugin.onPacketReceived(NetworkPacket("kdeconnect.ping")))
        assertTrue(plugin.onPacketReceived(NetworkPacket("kdeconnect.remoteitup.power").also { it["action"] = "unlock" }))
        assertTrue(sent.isEmpty())
    }
}
