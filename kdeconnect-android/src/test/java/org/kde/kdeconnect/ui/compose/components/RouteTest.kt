/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.ui.compose.components

import org.junit.Assert.assertEquals
import org.junit.Test

class RouteTest {
    @Test
    fun routeFollowsTheLinksThatAreUp() {
        assertEquals(Route.NONE, Route.of(emptySet()))
        assertEquals(Route.WIFI, Route.of(setOf("LanLinkProvider")))
        assertEquals(Route.BLUETOOTH, Route.of(setOf("BluetoothLinkProvider")))
        assertEquals(Route.BOTH, Route.of(setOf("LanLinkProvider", "BluetoothLinkProvider")))
    }
}
