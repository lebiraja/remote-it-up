/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.away.AwayManager
import org.kde.kdeconnect.helpers.security.SslHelper
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.PluginFactory.LoadablePlugin
import org.kde.kdeconnect_tp.BuildConfig
import org.kde.kdeconnect_tp.R
import java.net.InetSocketAddress

/**
 * Shows the laptop's screen here and controls it. The laptop lets only this phone in, with a
 * key that was accepted there once. See docs/laptop-screen.md.
 */
@LoadablePlugin
class LaptopScreenPlugin : Plugin() {
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Kept while the laptop is out of reach for a moment, so that the session can go on. */
    override val keepAliveWhenUnreachable = true

    val session by lazy {
        ScreenSession(
            object : ScreenSession.Laptop {
                override fun send(vararg body: Pair<String, String>) {
                    device.sendPacket(NetworkPacket(PACKET_TYPE_SCREEN_REQUEST).also { np -> body.forEach { (name, value) -> np[name] = value } })
                }

                override fun sign(challenge: ByteArray): String? = try {
                    val message = ScreenKey.message(challenge, device.certificate, SslHelper.certificate)
                    Base64.encodeToString(ScreenKey.sign(device.deviceId, message), Base64.NO_WRAP)
                } catch (e: Exception) {
                    Log.w("KDE/LaptopScreen", "key unusable", e)
                    null
                }

                override fun connect(door: ScreenSession.Door, events: ScreenSession.Events): ScreenSession.Connection? {
                    val address = device.lanAddress?.let { InetSocketAddress(it, door.port) }
                        ?: AwayManager.of(context).address(device.deviceId, door.port) ?: return null
                    return RdpConnection(context, door, address, device.certificate, events).also { it.start() }
                }
            },
            ::after,
        )
    }

    fun after(ms: Long, action: () -> Unit): () -> Unit {
        val task = Runnable(action)
        main.postDelayed(task, ms)
        return { main.removeCallbacks(task) }
    }

    override val displayName: String
        get() = context.getString(R.string.screen_plugin)

    override val description: String
        get() = context.getString(R.string.screen_plugin_desc)

    override val isCompatible: Boolean
        get() = super.isCompatible && BuildConfig.HAS_LAPTOP_SCREEN && Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" }

    override fun onCreate() {
        main.post { session.onLinked() }
    }

    /** Switched off, or the app's service ends. Not called for a lost link, see [keepAliveWhenUnreachable]. */
    override fun onDestroy() {
        main.post { session.stop() }
    }

    override fun onPacketReceived(np: NetworkPacket): Boolean {
        if (np.type != PACKET_TYPE_SCREEN) return false
        main.post { session.onPacket(np.getString("state")) { np.getString(it, "") } }
        return true
    }

    override fun onDeviceUnpaired(context: Context, deviceId: String) {
        ScreenKey.forget(deviceId)
        main.post { session.stop() }
    }

    override fun getUiButtons(): List<PluginUiButton> = listOf(
        PluginUiButton(context.getString(R.string.screen_button), R.drawable.riu_laptop) { LaptopScreenActivity.open(it, device.deviceId) },
    )

    override val supportedPacketTypes: Array<String> = arrayOf(PACKET_TYPE_SCREEN)
    override val outgoingPacketTypes: Array<String> = arrayOf(PACKET_TYPE_SCREEN_REQUEST)

    companion object {
        const val PACKET_TYPE_SCREEN = "kdeconnect.remoteitup.screen"
        const val PACKET_TYPE_SCREEN_REQUEST = "kdeconnect.remoteitup.screen.request"
    }
}
