/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.power

import android.app.Activity
import android.content.DialogInterface
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.PluginFactory.LoadablePlugin
import org.kde.kdeconnect_tp.R

/** Locks, suspends, restarts and shuts down the laptop. It cannot unlock it: see the approve plugin. */
@LoadablePlugin
class PowerPlugin : Plugin() {
    enum class Action(
        val key: String,
        @param:StringRes val label: Int,
        @param:StringRes val explained: Int,
        @param:StringRes val done: Int,
    ) {
        LOCK("lock", R.string.power_lock, R.string.power_lock, R.string.power_lock_done),
        SLEEP("sleep", R.string.power_sleep, R.string.power_sleep, R.string.power_sleep_done),
        RESTART("restart", R.string.power_restart, R.string.power_restart_explained, R.string.power_restart_done),
        SHUTDOWN("shutdown", R.string.power_shutdown, R.string.power_shutdown_explained, R.string.power_shutdown_done),
    }

    override val displayName: String
        get() = context.getString(R.string.power_plugin)

    override val description: String
        get() = context.getString(R.string.power_plugin_desc)

    override fun getUiButtons(): List<PluginUiButton> = listOf(
        PluginUiButton(context.getString(R.string.power_lock), R.drawable.riu_lock) { request(Action.LOCK) },
        PluginUiButton(context.getString(R.string.power_menu), R.drawable.riu_power) { choose(it) },
    )

    fun request(action: Action) {
        val np = NetworkPacket(PACKET_TYPE_POWER_REQUEST)
        np["action"] = action.key
        device.sendPacket(np)
    }

    /** Two steps: nothing is chosen at first, and the button names what it is about to do. */
    private fun choose(activity: Activity) {
        val choices = listOf(Action.SLEEP, Action.RESTART, Action.SHUTDOWN)
        var chosen: Action? = null
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(device.name)
            .setSingleChoiceItems(choices.map { activity.getString(it.explained) }.toTypedArray(), -1) { dialog, index ->
                chosen = choices[index]
                (dialog as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).apply {
                    setText(choices[index].label)
                    isEnabled = true
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.power_choose) { _, _ -> chosen?.let(::request) }
            .show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = false
    }

    override fun onPacketReceived(np: NetworkPacket): Boolean {
        if (np.type != PACKET_TYPE_POWER) return false
        val action = Action.entries.find { it.key == np.getString("action") } ?: return true
        val text = context.getString(if (np.getBoolean("done", false)) action.done else R.string.power_failed, device.name)
        Handler(Looper.getMainLooper()).post { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
        return true
    }

    override val supportedPacketTypes: Array<String> = arrayOf(PACKET_TYPE_POWER)
    override val outgoingPacketTypes: Array<String> = arrayOf(PACKET_TYPE_POWER_REQUEST)

    companion object {
        const val PACKET_TYPE_POWER = "kdeconnect.remoteitup.power"
        const val PACKET_TYPE_POWER_REQUEST = "kdeconnect.remoteitup.power.request"
    }
}
