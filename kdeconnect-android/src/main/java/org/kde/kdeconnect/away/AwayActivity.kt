/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.PluginFactory.LoadablePlugin
import org.kde.kdeconnect.ui.compose.KdeTheme
import org.kde.kdeconnect_tp.R

/** The page for one laptop, opened from its device page. */
class AwayActivity : FragmentActivity() {
    val deviceId: String get() = intent.getStringExtra(DEVICE_ID).orEmpty()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val device = KdeConnect.getInstance().getDevice(deviceId)
        if (device == null || !device.isPaired) return finish()
        window.setHideOverlayWindows(true) // nothing may cover what the finger is for
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val manager = AwayManager.of(this)
        setContent {
            KdeTheme(this) {
                val now by manager.state.collectAsStateWithLifecycle()
                AwayScreen(now, manager, onBack = ::finish)
            }
        }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { manager.show(this@AwayActivity, device) } }
    }

    companion object {
        private const val DEVICE_ID = "deviceId"

        fun intent(context: Context, deviceId: String): Intent = Intent(context, AwayActivity::class.java).putExtra(DEVICE_ID, deviceId)
    }
}

/** What both say about Away while they are near: the setup and the checks. */
@LoadablePlugin
class AwayPlugin : Plugin() {
    override val displayName: String get() = context.getString(R.string.away_title)
    override val description: String get() = context.getString(R.string.away_plugin_desc)

    override fun onCreate() = AwayManager.of(context).askForCertificate(device)

    override fun onPacketReceived(np: NetworkPacket): Boolean {
        AwayManager.of(context).onNear(device, np)
        return true
    }

    override fun onDeviceUnpaired(context: Context, deviceId: String) = AwayManager.of(context).forget(deviceId)

    override val supportedPacketTypes: Array<String> = arrayOf(AwayLink.PACKET_TYPE_AWAY, AwayLink.PACKET_TYPE_LAPTOP)
    override val outgoingPacketTypes: Array<String> = arrayOf(AwayLink.PACKET_TYPE_AWAY_REQUEST)
}
