/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import org.junit.Assert.assertEquals
import org.junit.Test
import org.kde.kdeconnect.away.AwayState.Problem
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException

class CarrierProblemTest {
    private fun problem(t: Throwable = IOException(), code: Int? = null, body: String = "", online: Boolean = true) =
        problemOf(code, body, t) { online }

    @Test
    fun aRelayThatIsNotFoundIsNotAPhoneWithoutInternet() {
        assertEquals(Problem.RELAY_SILENT, problem(UnknownHostException()))
        assertEquals(Problem.RELAY_SILENT, problem(ConnectException()))
    }

    @Test
    fun withoutInternetThePhoneSaysSo() {
        assertEquals(Problem.NO_INTERNET, problem(UnknownHostException(), online = false))
        assertEquals(Problem.NO_INTERNET, problem(ConnectException(), online = false))
    }

    @Test
    fun whatTheRelayAnsweredCounts() {
        assertEquals(Problem.NOT_ALLOWED, problem(code = 403, online = false))
        assertEquals(Problem.DAILY_LIMIT, problem(code = 429))
        assertEquals(Problem.DAILY_LIMIT, problem(code = 503, body = "error code: 1027"))
        assertEquals(Problem.RELAY_SILENT, problem(code = 502))
    }
}
