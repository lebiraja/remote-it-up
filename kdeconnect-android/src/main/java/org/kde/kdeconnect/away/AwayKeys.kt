/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * The two keys of Away. Both stay inside the Android Keystore.
 * Lock 1, the relay's door: a key without a fingerprint, whose certificate Lebi signs at Cloudflare.
 * Lock 3, the permission: a key that needs a fingerprint for every single signature.
 * Lock 2 is the pairing key that KDE Connect has already, see [Seal].
 */
internal object AwayKeys {
    private const val DOOR = "remoteitup.away.door"
    private const val OPEN = "remoteitup.away.open"

    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    val exist: Boolean get() = store.run { containsAlias(DOOR) && containsAlias(OPEN) }
    val permission: String get() = Base64.encodeToString(store.getCertificate(OPEN).publicKey.encoded, Base64.NO_WRAP)

    /** Makes what is missing or dead. [anew]: both, for example after Cloudflare took the certificate back. */
    fun prepare(anew: Boolean) {
        val fresh = anew || !store.containsAlias(DOOR)
        if (fresh) {
            generate(DOOR) {
                // TLS hashes by itself and hands over the result
                setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384)
            }
        }
        if (!fresh && runCatching { lockedSignature() }.isSuccess) return
        generate(OPEN) {
            setDigests(KeyProperties.DIGEST_SHA256)
            setUserAuthenticationRequired(true)
            setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            setInvalidatedByBiometricEnrollment(true)
        }
    }

    private fun generate(name: String, limits: KeyGenParameterSpec.Builder.() -> Unit) {
        val spec = KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).apply(limits).build()
        KeyPairGenerator.getInstance("EC", "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
    }

    fun forget() = store.run {
        deleteEntry(DOOR)
        deleteEntry(OPEN)
    }

    /** What Cloudflare has to sign, as PEM. It names nothing about the phone. */
    fun request(): String {
        val signer = JcaContentSignerBuilder("SHA256withECDSA").build(store.getKey(DOOR, null) as PrivateKey)
        val request = JcaPKCS10CertificationRequestBuilder(X500Name("CN=remote-it-up phone"), store.getCertificate(DOOR).publicKey).build(signer)
        return pem("CERTIFICATE REQUEST", request.encoded)
    }

    internal fun pem(what: String, der: ByteArray): String =
        "-----BEGIN $what-----\n${Base64.encodeToString(der, Base64.NO_WRAP).chunked(64).joinToString("\n")}\n-----END $what-----\n"

    /** Null if it is not a certificate for this phone's key. */
    fun parse(pem: String): X509Certificate? = try {
        (CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream()) as X509Certificate)
            .takeIf { it.publicKey.encoded.contentEquals(store.getCertificate(DOOR).publicKey.encoded) }
    } catch (_: Exception) {
        null
    }

    /** For the relay only. Its own certificate is checked as for every website. */
    fun door(certificate: X509Certificate): Pair<SSLSocketFactory, X509TrustManager> {
        val key = store.getKey(DOOR, null) as PrivateKey
        val keys = object : X509ExtendedKeyManager() {
            override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = DOOR
            override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = arrayOf(DOOR)
            override fun getCertificateChain(alias: String?) = arrayOf(certificate)
            override fun getPrivateKey(alias: String?) = key
            override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
            override fun getServerAliases(type: String?, issuers: Array<out Principal>?): Array<String>? = null
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
            init(null as KeyStore?)
            trustManagers.filterIsInstance<X509TrustManager>().single()
        }
        val context = SSLContext.getInstance("TLS").apply { init(arrayOf(keys), arrayOf(trust), null) }
        return context.socketFactory to trust
    }

    /** Works for one signature, after BiometricPrompt has unlocked it. Throws if a new finger was added since. */
    fun lockedSignature(): Signature =
        Signature.getInstance("SHA256withECDSA").apply { initSign(store.getKey(OPEN, null) as PrivateKey) }

    /** The same as PhoneAuth::message on the laptop, for the purpose "away". */
    fun message(challenge: ByteArray, laptop: Certificate, own: Certificate): ByteArray {
        fun hash(certificate: Certificate) = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        return "remote-it-up away v1\n".toByteArray() + challenge + hash(laptop) + hash(own)
    }
}

/** What setup left behind. Which laptop, where to, and the certificate for the door. */
internal class AwaySettings(context: Context) {
    private val prefs = context.getSharedPreferences("away", Context.MODE_PRIVATE)

    var laptop: String? by Kept("laptop")
    var host: String? by Kept("host")
    var certificate: String? by Kept("certificate")
    var goodbye: String? by Kept("goodbye")
    var lastSeen: Long
        get() = prefs.getLong("lastSeen", 0)
        set(value) = prefs.edit { putLong("lastSeen", value) }

    fun clear() = prefs.edit { clear() }

    private inner class Kept(private val name: String) {
        operator fun getValue(self: Any?, property: kotlin.reflect.KProperty<*>): String? = prefs.getString(name, null)
        operator fun setValue(self: Any?, property: kotlin.reflect.KProperty<*>, value: String?) = prefs.edit { putString(name, value) }
    }
}
