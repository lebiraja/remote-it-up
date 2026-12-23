/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** Both keys live in the Android Keystore and cannot be read back out of it. */
object Keys {
    private const val APPROVE = "remoteitup.approve"
    private const val CHANNEL = "remoteitup.channel"
    private val SIGN_PREFIX = "phonesudo-approve-v1\u0000".toByteArray()

    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    val channel: SecretKey? get() = store.getKey(CHANNEL, null) as SecretKey?
    val publicKey: ByteArray? get() = store.getCertificate(APPROVE)?.publicKey?.encoded

    fun laptop(context: Context): String? = prefs(context).getString("laptop", null)

    private fun prefs(context: Context) = context.getSharedPreferences("approve_pairing", Context.MODE_PRIVATE)

    fun pair(context: Context, channelKey: ByteArray, laptop: String) {
        // Needs a fingerprint for every single signature, and dies if a new one is enrolled.
        val spec = KeyGenParameterSpec.Builder(APPROVE, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            .setInvalidatedByBiometricEnrollment(true)
            .build()
        KeyPairGenerator.getInstance("EC", "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
        store.setEntry(
            CHANNEL,
            KeyStore.SecretKeyEntry(SecretKeySpec(channelKey, "AES")),
            KeyProtection.Builder(KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        prefs(context).edit().putString("laptop", laptop).apply()
    }

    fun forget(context: Context) {
        store.deleteEntry(APPROVE)
        store.deleteEntry(CHANNEL)
        prefs(context).edit().clear().apply()
    }

    /** A signature that only works after BiometricPrompt has unlocked it. */
    fun lockedSignature(): Signature =
        Signature.getInstance("SHA256withECDSA").apply { initSign(store.getKey(APPROVE, null) as PrivateKey) }

    fun sign(unlocked: Signature, request: ByteArray): ByteArray {
        unlocked.update(SIGN_PREFIX)
        unlocked.update(request)
        return unlocked.sign()
    }
}
