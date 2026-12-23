/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Phone side of the wire protocol. The format is described in phonesudo/laptop/src/proto.rs. */
class Channel(input: InputStream, private val output: OutputStream, private val key: SecretKey) {
    private val hello = ByteArray(16).also { SecureRandom().nextBytes(it) }
    private val input = DataInputStream(input)
    private var sent = 0
    private var received = 0

    init {
        output.write(hello)
    }

    private fun aad(direction: Char, index: Int): ByteArray =
        "phonesudo/1/$direction".toByteArray() + ByteBuffer.allocate(4).putInt(index).array() + hello

    fun send(plain: ByteArray) {
        // Keystore picks the IV itself.
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad('P', sent++))
        val body = cipher.iv + cipher.doFinal(plain)
        output.write(ByteBuffer.allocate(4).putInt(body.size).array() + body)
    }

    fun receive(): ByteArray {
        val length = input.readInt()
        if (length !in 28..MAX_FRAME) throw IOException("frame length")
        val body = ByteArray(length).also { input.readFully(it) }
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, body, 0, 12))
        cipher.updateAAD(aad('L', received++))
        return cipher.doFinal(body, 12, length - 12)
    }

    /** Blocks until the laptop hangs up. */
    fun awaitHangup() {
        try {
            input.read()
        } catch (_: IOException) {
        }
    }

    private companion object {
        const val AES = "AES/GCM/NoPadding"
        const val MAX_FRAME = 64 * 1024
    }
}
