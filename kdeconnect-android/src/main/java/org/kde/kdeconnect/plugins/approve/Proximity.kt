/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import android.content.Context
import android.content.IntentFilter
import android.net.ConnectivityManager
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.KdeConnect
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Whether the laptop is really beside this phone. A shared Wi-Fi proves nothing: on a campus
 * the laptop can be in another building. Bluetooth, the USB cable and this phone's own hotspot do.
 * Anything unclear counts as not near.
 */
object Proximity {
    /** A request that KDE Connect passed on from [device]. */
    fun ofDevice(context: Context, device: Device): Boolean =
        hasBluetooth(device) || isOwnHotspot(context, device.lanLocalAddress)

    /** A connection the laptop made itself. The channel key shows that it is the laptop, but not which device. */
    fun ofSocket(context: Context, local: InetAddress, peer: InetAddress): Boolean =
        // A cable shows up as loopback, but so does adb over Wi-Fi.
        (peer.isLoopbackAddress && isCablePlugged(context)) ||
            isOwnHotspot(context, local) ||
            KdeConnect.getInstance().devices.values.any { hasBluetooth(it) }

    internal fun hasBluetooth(device: Device): Boolean =
        device.isPaired && ApprovePlugin.PACKET_TYPE_APPROVE in device.deviceInfo.outgoingCapabilities.orEmpty() &&
            BLUETOOTH in device.linkNamesFlow.value

    private fun isCablePlugged(context: Context): Boolean {
        // Sticky: Android hands over the last state at once. A charger is never "configured".
        val usb = context.registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE"))
        return usb != null && usb.getBooleanExtra("connected", false) && usb.getBooleanExtra("configured", false)
    }

    internal fun isOwnHotspot(context: Context, local: InetAddress?): Boolean {
        if (local == null || local.isLoopbackAddress) return false
        return try {
            val name = NetworkInterface.getByInetAddress(local)?.name ?: return false
            val manager = context.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION") // The callback that replaces it cannot answer right now
            val joined = manager.allNetworks.mapNotNull { manager.getLinkProperties(it)?.interfaceName }
            isHotspotInterface(name, joined)
        } catch (e: Exception) {
            false
        }
    }

    /** A Wi-Fi or USB interface that is not one of the networks this phone has [joined] is one it offers. */
    internal fun isHotspotInterface(name: String, joined: Collection<String>): Boolean =
        joined.isNotEmpty() && name !in joined && OFFERED.matches(name)

    private const val BLUETOOTH = "BluetoothLinkProvider"
    private val OFFERED = Regex("(ap|swlan|softap|wlan|rndis|usb|ncm)[_a-z]*\\d+")
}
