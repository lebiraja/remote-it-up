/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kde.kdeconnect.Device
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProximityTest {
    private fun laptop(vararg links: String, paired: Boolean = true, approves: Boolean = true) = mockk<Device> {
        every { isPaired } returns paired
        every { deviceInfo.outgoingCapabilities } returns
            if (approves) setOf(ApprovePlugin.PACKET_TYPE_APPROVE) else emptySet()
        every { linkNamesFlow } returns MutableStateFlow(links.toSet())
    }

    @Test
    fun onlyBluetoothToThePairedLaptopIsNear() {
        assertTrue(Proximity.hasBluetooth(laptop("BluetoothLinkProvider")))
        assertTrue(Proximity.hasBluetooth(laptop("LanLinkProvider", "BluetoothLinkProvider")))
        assertFalse("same Wi-Fi", Proximity.hasBluetooth(laptop("LanLinkProvider")))
        assertFalse("not paired", Proximity.hasBluetooth(laptop("BluetoothLinkProvider", paired = false)))
        assertFalse("another device", Proximity.hasBluetooth(laptop("BluetoothLinkProvider", approves = false)))
    }

    @Test
    fun onlyANetworkThisPhoneOffersIsItsHotspot() {
        val joined = listOf("rmnet_data0", "wlan0", "tun0")
        for (name in listOf("wlan1", "swlan0", "ap0", "softap0", "ap_br_wlan2", "rndis0", "ncm0")) {
            assertTrue(name, Proximity.isHotspotInterface(name, joined))
        }
        for (name in listOf("wlan0", "tun0", "tun1", "rmnet_data0", "rmnet_data1", "v4-rmnet_data0", "lo")) {
            assertFalse(name, Proximity.isHotspotInterface(name, joined))
        }
        assertFalse("networks unknown", Proximity.isHotspotInterface("wlan0", emptyList()))
    }

    @Test
    fun everythingButTheLockScreenNeedsNear() {
        assertFalse(Approver.needsNear(JSONObject().put("service", "unlock")))
        for (service in listOf("sudo", "polkit-1", "su", "test", "")) {
            assertTrue(service, Approver.needsNear(JSONObject().put("service", service)))
        }
        assertTrue(Approver.needsNear(JSONObject()))
    }

    @Test
    fun aWireThatDoesNotKnowIsNotNear() = assertFalse(RelayedWire { }.isNear())
}
