/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.Certificate
import java.security.spec.ECGenParameterSpec

/**
 * The key that lets this phone onto one laptop's screen. It cannot leave the Android Keystore and
 * only signs while the phone is unlocked. It asks for no fingerprint: the laptop was told once to
 * trust this phone, and a tap should be enough. It is not the one that approves sudo.
 */
object ScreenKey {
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun alias(deviceId: String) = "remoteitup.screen.tap.$deviceId"

    /** Until 0.7.0 it needed a fingerprint for every signature. */
    private fun oldAlias(deviceId: String) = "remoteitup.screen.$deviceId"

    /** The public key. Makes a new one if there is none. */
    fun prepare(deviceId: String): ByteArray {
        if (!store.containsAlias(alias(deviceId))) create(deviceId)
        return store.getCertificate(alias(deviceId)).publicKey.encoded
    }

    private fun create(deviceId: String) {
        store.deleteEntry(oldAlias(deviceId))
        val spec = KeyGenParameterSpec.Builder(alias(deviceId), KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUnlockedDeviceRequired(true)
            .build()
        KeyPairGenerator.getInstance("EC", "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
    }

    fun sign(deviceId: String, message: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(store.getKey(alias(deviceId), null) as PrivateKey)
        update(message)
        sign()
    }

    fun forget(deviceId: String) {
        store.deleteEntry(alias(deviceId))
        store.deleteEntry(oldAlias(deviceId))
    }

    /** Keep in sync with ScreenAuth::message() on the laptop. */
    fun message(challenge: ByteArray, laptop: Certificate, phone: Certificate): ByteArray =
        "remote-it-up screen v1\n".toByteArray() + challenge + sha256(laptop) + sha256(phone)

    private fun sha256(certificate: Certificate) = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
}
