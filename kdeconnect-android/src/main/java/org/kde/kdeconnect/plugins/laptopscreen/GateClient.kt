/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/**
 * The phone's end of the laptop's gate: TLS 1.3, where this phone shows its pairing certificate and
 * accepts only the laptop's. What comes through is offered on a socket in a private folder of the app.
 */
class GateClient(private val key: PrivateKey, private val own: Certificate, private val laptop: Certificate) : Closeable {
    class WrongLaptop : IOException()

    private val open = mutableListOf<Closeable>()
    private var closed = false

    private fun <T : Closeable> keep(closeable: T): T = synchronized(open) {
        if (closed) {
            closeable.close()
            throw IOException("closed")
        }
        open += closeable
        closeable
    }

    /** Blocks until the laptop let this phone in. One client may then connect to the returned path. */
    fun connect(address: InetSocketAddress, folder: File): File {
        val tls = handshake(address)
        val path = File(folder, UUID.randomUUID().toString().take(8))
        val bound = keep(LocalSocket())
        bound.bind(LocalSocketAddress(path.path, LocalSocketAddress.Namespace.FILESYSTEM))
        val server = try {
            keep(LocalServerSocket(bound.fileDescriptor))
        } catch (e: IOException) {
            path.delete()
            throw e
        }
        thread(name = "screen-gate") {
            try {
                val local = keep(server.accept())
                path.delete()
                thread(name = "screen-gate-out") { pump({ local.inputStream }, { tls.outputStream }) }
                pump({ tls.inputStream }, { local.outputStream })
            } catch (_: IOException) {
                close()
            } finally {
                path.delete()
            }
        }
        return path
    }

    private fun handshake(address: InetSocketAddress): SSLSocket {
        val plain = keep(Socket())
        plain.connect(address, CONNECT_MS)
        plain.tcpNoDelay = true
        noticeLoss(plain)
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("own", key, CharArray(0), arrayOf(own))
        }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, CharArray(0)) }
        val context = SSLContext.getInstance("TLSv1.3").apply { init(managers.keyManagers, arrayOf(Pinned(laptop)), null) }
        val tls = keep(context.socketFactory.createSocket(plain, address.hostString, address.port, true) as SSLSocket)
        tls.enabledProtocols = arrayOf("TLSv1.3")
        tls.soTimeout = CONNECT_MS
        try {
            tls.startHandshake()
        } catch (e: SSLException) {
            if (generateSequence<Throwable>(e) { it.cause }.any { it is CertificateException }) throw WrongLaptop()
            throw e
        }
        tls.soTimeout = 0
        return tls
    }

    /** Lets the kernel tell when the laptop is gone, also while nothing moves on the screen. */
    private fun noticeLoss(socket: Socket) {
        socket.keepAlive = true
        ParcelFileDescriptor.fromSocket(socket).use { copy ->
            // TCP_KEEPIDLE, TCP_KEEPINTVL, TCP_KEEPCNT and TCP_USER_TIMEOUT, which have no names in the SDK
            listOf(4 to 4, 5 to 2, 6 to 3, 18 to 8000).forEach { (option, value) ->
                Os.setsockoptInt(copy.fileDescriptor, OsConstants.IPPROTO_TCP, option, value)
            }
        }
    }

    /** Even asking a closed socket for its streams throws. */
    private fun pump(source: () -> InputStream, sink: () -> OutputStream) {
        val buffer = ByteArray(64 * 1024)
        try {
            val from = source()
            val to = sink()
            while (true) {
                val count = from.read(buffer)
                if (count < 0) break
                to.write(buffer, 0, count)
                to.flush()
            }
        } catch (_: IOException) {
        }
        close() // one direction is no use without the other
    }

    override fun close() {
        val all = synchronized(open) {
            closed = true
            open.toList().also { open.clear() }
        }
        // A thread that waits in read() or accept() on these only wakes up from this, not from close()
        all.filterIsInstance<LocalSocket>().forEach {
            try {
                Os.shutdown(it.fileDescriptor, OsConstants.SHUT_RDWR)
            } catch (_: Exception) { // not connected, or gone already
            }
        }
        all.asReversed().forEach {
            try {
                it.close()
            } catch (_: IOException) {
            }
        }
    }

    @Suppress("CustomX509TrustManager") // stricter than the usual one: exactly one certificate is right
    private class Pinned(private val expected: Certificate) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = throw CertificateException()
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
            if (chain.isEmpty() || !chain[0].encoded.contentEquals(expected.encoded)) throw CertificateException("not the paired laptop")
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        const val CONNECT_MS = 5000
    }
}
