/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.ui.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** KDE must not get the bug reports of this fork, nor should its links look like ours. */
class AboutLinksTest {
    @Test
    fun linksLeadToThisProject() {
        val repo = "https://github.com/lebiraja/remote-it-up"
        assertEquals("$repo/issues", applicationAboutData.bugURL)
        assertEquals(repo, applicationAboutData.sourceCodeURL)
        assertNull(applicationAboutData.websiteURL)
        assertNull(applicationAboutData.donateURL)
    }
}
