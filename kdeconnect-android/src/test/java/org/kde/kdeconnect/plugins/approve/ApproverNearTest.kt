/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.DataInputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Plays the laptop's side of the wire against the real [Approver]. */
@RunWith(RobolectricTestRunner::class)
class ApproverNearTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val key = SecretKeySpec(ByteArray(32) { 7 }, "AES")

    @Before
    fun setUp() {
        mockkObject(Keys)
        every { Keys.channel } returns key
        // Lets a request that passes the check end at once, with "noui"
        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
    }

    @After
    fun tearDown() = unmockkObject(Keys)

    private fun answer(service: String, near: Boolean): String {
        val fromLaptop = PipedOutputStream()
        val toLaptop = PipedInputStream(64 * 1024)
        val wire = object : Wire {
            override val input = PipedInputStream(fromLaptop, 64 * 1024)
            override val output = PipedOutputStream(toLaptop)
            override fun isNear() = near
            override fun waitForPerson() = Unit
            override fun close() = output.close()
        }
        Approver(context).handle(wire)

        val reader = DataInputStream(toLaptop)
        val hello = ByteArray(16).also { reader.readFully(it) }
        fun aad(direction: Char) = "phonesudo/1/$direction".toByteArray() + ByteArray(4) + hello
        val request = JSONObject().put("t", "auth").put("service", service).put("cmd", "true").toString()
        val seal = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key); updateAAD(aad('L')) }
        val sealed = seal.iv + seal.doFinal(request.toByteArray())
        fromLaptop.write(ByteBuffer.allocate(4).putInt(sealed.size).array() + sealed)
        fromLaptop.flush()

        val reply = ByteArray(reader.readInt()).also { reader.readFully(it) }
        val open = Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, reply, 0, 12)); updateAAD(aad('P')) }
        return JSONObject(String(open.doFinal(reply, 12, reply.size - 12))).getString("why")
    }

    @Test(timeout = 10_000)
    fun sudoFromFarAwayIsRefusedBeforeAnythingIsShown() {
        assertEquals("far", answer("sudo", near = false))
        assertEquals("far", answer("polkit-1", near = false))
    }

    @Test(timeout = 10_000)
    fun nearAndTheLockScreenGoOn() {
        assertEquals("noui", answer("sudo", near = true))
        assertEquals("noui", answer("unlock", near = false))
    }
}
