/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.InvalidKeyException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.UnrecoverableKeyException
import java.security.cert.Certificate
import java.security.spec.ECGenParameterSpec

/**
 * The key that lets this phone onto one laptop's screen. It lives in the Android Keystore, needs a
 * fingerprint for every signature, and is not the one that approves sudo.
 */
object ScreenKey {
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun alias(deviceId: String) = "remoteitup.screen.$deviceId"

    /** The public key. Makes a new one if there is none, or if a newly added fingerprint ended the old one. */
    fun prepare(deviceId: String): ByteArray {
        if (!isUsable(deviceId)) create(deviceId)
        return store.getCertificate(alias(deviceId)).publicKey.encoded
    }

    private fun isUsable(deviceId: String): Boolean = try {
        store.containsAlias(alias(deviceId)).also { if (it) lockedSignature(deviceId) }
    } catch (_: InvalidKeyException) { // KeyPermanentlyInvalidatedException is one
        false
    } catch (_: UnrecoverableKeyException) {
        false
    }

    private fun create(deviceId: String) {
        val spec = KeyGenParameterSpec.Builder(alias(deviceId), KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            .setInvalidatedByBiometricEnrollment(true)
            .build()
        KeyPairGenerator.getInstance("EC", "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
    }

    /** A signature that only works after BiometricPrompt has unlocked it. */
    fun lockedSignature(deviceId: String): Signature =
        Signature.getInstance("SHA256withECDSA").apply { initSign(store.getKey(alias(deviceId), null) as PrivateKey) }

    fun forget(deviceId: String) = store.deleteEntry(alias(deviceId))

    /** Keep in sync with ScreenAuth::message() on the laptop. */
    fun message(challenge: ByteArray, laptop: Certificate, phone: Certificate): ByteArray =
        "remote-it-up screen v1\n".toByteArray() + challenge + sha256(laptop) + sha256(phone)

    private fun sha256(certificate: Certificate) = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
}
