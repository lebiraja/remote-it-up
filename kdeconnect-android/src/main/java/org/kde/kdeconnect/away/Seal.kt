/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLException
import javax.net.ssl.X509TrustManager

/**
 * Lock 2: TLS 1.3 with the laptop, over any two byte streams. This phone shows its pairing
 * certificate and accepts only the laptop's. Whoever carries the bytes can read and change nothing.
 */
internal class Seal(
    private val from: InputStream,
    private val to: OutputStream,
    key: PrivateKey,
    own: Certificate,
    private val laptop: Certificate,
) : Closeable {
    class WrongLaptop(cause: Throwable) : IOException("not the paired laptop", cause)

    private val engine: SSLEngine = context(key, own, laptop).createSSLEngine().apply {
        useClientMode = true
        enabledProtocols = arrayOf(VERSION)
        sslParameters = sslParameters.apply { applicationProtocols = arrayOf(PROTOCOL) }
    }
    private val writing = Any()
    private val sealed = ByteBuffer.allocate(engine.session.packetBufferSize * 2).apply { flip() }
    private var plain = ByteBuffer.allocate(engine.session.applicationBufferSize * 2).apply { flip() }

    fun handshake() {
        try {
            engine.beginHandshake()
            while (true) {
                when (engine.handshakeStatus!!) {
                    HandshakeStatus.NEED_WRAP -> wrap(EMPTY.duplicate())
                    HandshakeStatus.NEED_TASK -> runTasks()
                    HandshakeStatus.NEED_UNWRAP, HandshakeStatus.NEED_UNWRAP_AGAIN -> if (!unwrap()) throw EOFException()
                    HandshakeStatus.FINISHED, HandshakeStatus.NOT_HANDSHAKING -> break
                }
            }
        } catch (e: SSLException) {
            if (generateSequence<Throwable>(e) { it.cause }.any { it is CertificateException }) throw WrongLaptop(e)
            throw e
        }
        // The checks above already refuse anything else. This is the one place to see it.
        if (engine.session.protocol != VERSION || engine.applicationProtocol != PROTOCOL ||
            !engine.session.peerCertificates[0].encoded.contentEquals(laptop.encoded)
        ) throw SSLException("not sealed as agreed")
    }

    val input: InputStream = object : InputStream() {
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (!plain.hasRemaining()) {
                if (!unwrap()) return -1
                if (engine.handshakeStatus == HandshakeStatus.NEED_TASK) runTasks()
                if (engine.handshakeStatus == HandshakeStatus.NEED_WRAP) wrap(EMPTY.duplicate()) // new keys
            }
            return minOf(len, plain.remaining()).also { plain.get(b, off, it) }
        }

        override fun close() = this@Seal.close()
    }

    val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()))
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len > 0) wrap(ByteBuffer.wrap(b, off, len))
        }
        override fun flush() = to.flush()
        override fun close() = this@Seal.close()
    }

    private fun wrap(source: ByteBuffer) = synchronized(writing) {
        val out = ByteBuffer.allocate(engine.session.packetBufferSize)
        do {
            out.clear()
            val result = engine.wrap(source, out)
            if (result.status == SSLEngineResult.Status.CLOSED && source.hasRemaining()) throw IOException("closed")
            to.write(out.array(), 0, out.position())
        } while (source.hasRemaining())
        to.flush()
    }

    /** Opens the next record. False if the other side has properly ended. */
    private fun unwrap(): Boolean {
        while (true) {
            plain.compact()
            val result = try {
                engine.unwrap(sealed, plain)
            } finally {
                plain.flip()
            }
            when (result.status!!) {
                SSLEngineResult.Status.OK -> return true
                SSLEngineResult.Status.CLOSED -> return false
                SSLEngineResult.Status.BUFFER_OVERFLOW ->
                    plain = ByteBuffer.allocate(plain.capacity() * 2).put(plain).apply { flip() }
                SSLEngineResult.Status.BUFFER_UNDERFLOW -> {
                    sealed.compact()
                    val n = try {
                        from.read(sealed.array(), sealed.position(), sealed.remaining())
                    } finally {
                        sealed.flip()
                    }
                    // Without the other side's "the end" it was cut off, by whoever.
                    if (n < 0) throw EOFException("cut off")
                    sealed.limit(sealed.limit() + n)
                }
            }
        }
    }

    private fun runTasks() {
        while (true) (engine.delegatedTask ?: break).run()
    }

    override fun close() {
        from.close()
        to.close()
    }

    @Suppress("CustomX509TrustManager") // stricter than the usual one: exactly one certificate is right
    private class Pinned(private val expected: Certificate) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = throw CertificateException()
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
            if (chain.size != 1 || !chain[0].encoded.contentEquals(expected.encoded)) throw CertificateException("not the paired laptop")
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        const val PROTOCOL = "riu-away/1"
        private const val VERSION = "TLSv1.3"
        private val EMPTY = ByteBuffer.allocate(0)

        private fun context(key: PrivateKey, own: Certificate, laptop: Certificate): SSLContext {
            val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setKeyEntry("own", key, CharArray(0), arrayOf(own))
            }
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, CharArray(0)) }
            return SSLContext.getInstance(VERSION).apply { init(managers.keyManagers, arrayOf(Pinned(laptop)), null) }
        }
    }
}
