/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Lets the laptop's root helper reach the phone without kdeconnectd: for pairing over the
 * cable, and when the desktop link is down. Idle cost is one blocked accept().
 */
class DirectListener(private val context: Context, private val approver: Approver) {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = true
    private var mdns: NsdManager.RegistrationListener? = null

    fun start() {
        thread(name = "approve-accept") { listen() }
        advertise()
    }

    fun stop() {
        running = false
        server?.close()
        mdns?.let { context.getSystemService(NsdManager::class.java).unregisterService(it) }
        mdns = null
    }

    /** Keeps a listening socket for as long as the service lives, whatever the network does. */
    private fun listen() {
        var wait = 1_000L
        while (running) {
            try {
                ServerSocket().use { s ->
                    server = s
                    s.reuseAddress = true
                    s.bind(InetSocketAddress(PORT))
                    wait = 1_000L
                    while (running) accept(s.accept())
                }
            } catch (e: Exception) {
                if (!running) return
                Log.w(Approver.TAG, "listening again in $wait ms: $e")
                Thread.sleep(wait)
                wait = (wait * 2).coerceAtMost(60_000L)
            }
        }
    }

    private fun accept(socket: Socket) {
        try {
            if (!isLocal(socket.inetAddress)) throw SecurityException("not a local address")
            socket.soTimeout = 5_000
            socket.tcpNoDelay = true
            approver.handle(SocketWire(context, socket))
        } catch (e: Exception) {
            socket.close()
        }
    }

    /** Local networks and the USB cable only, never the mobile network's public side. Says nothing about being near. */
    private fun isLocal(a: InetAddress) = a.isSiteLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress

    private class SocketWire(private val context: Context, private val socket: Socket) : Wire {
        override val input = socket.getInputStream()!!
        override val output = socket.getOutputStream()!!

        override fun isNear() = Proximity.ofSocket(context, socket.localAddress, socket.inetAddress)

        /** If the laptop drops off the network, clear the popup instead of blocking the next request. */
        override fun waitForPerson() {
            socket.soTimeout = 0
            socket.keepAlive = true
            ParcelFileDescriptor.fromSocket(socket).use { fd ->
                // TCP_KEEPIDLE, TCP_KEEPINTVL and TCP_KEEPCNT, which Android does not name.
                for ((option, value) in listOf(4 to 3, 5 to 2, 6 to 3)) {
                    Os.setsockoptInt(fd.fileDescriptor, OsConstants.IPPROTO_TCP, option, value)
                }
            }
        }

        override fun close() = socket.close()
    }

    private fun advertise() {
        val info = NsdServiceInfo().apply {
            serviceName = "phonesudo"
            serviceType = "_phonesudo._tcp"
            port = PORT
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) = Unit
            override fun onServiceUnregistered(i: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) = Unit
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {
                Log.w(Approver.TAG, "mdns failed $e")
            }
        }
        mdns = listener
        context.getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    private companion object {
        const val PORT = 47123
    }
}
