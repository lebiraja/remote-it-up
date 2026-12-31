// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package dev.remoteitup.phonesudo

import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Phone side of the wire protocol. The format is described in laptop/src/proto.rs. */
class Channel(val socket: Socket, private val key: SecretKey) {
    private val hello = ByteArray(16).also { SecureRandom().nextBytes(it) }
    private val input = DataInputStream(socket.getInputStream())
    private var sent = 0
    private var received = 0

    init {
        socket.getOutputStream().write(hello)
    }

    private fun aad(direction: Char, index: Int): ByteArray =
        "phonesudo/1/$direction".toByteArray() + ByteBuffer.allocate(4).putInt(index).array() + hello

    fun send(plain: ByteArray) {
        // Keystore picks the IV itself.
        val cipher = Cipher.getInstance(AES)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad('P', sent++))
        val body = cipher.iv + cipher.doFinal(plain)
        socket.getOutputStream().write(ByteBuffer.allocate(4).putInt(body.size).array() + body)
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
