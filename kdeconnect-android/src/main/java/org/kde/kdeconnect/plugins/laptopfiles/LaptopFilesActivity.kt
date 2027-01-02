/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopfiles

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect_tp.R

class LaptopFilesActivity : ComponentActivity() {
    private lateinit var plugin: LaptopFilesPlugin

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val found = KdeConnect.getInstance().getDevicePlugin<LaptopFilesPlugin>(intent.getStringExtra(EXTRA_DEVICE_ID))
        if (found == null) {
            finish()
            return
        }
        plugin = found

        if (savedInstanceState == null && plugin.device.isReachable) {
            plugin.openRoots()
        }

        setContent {
            val deviceName by plugin.device.nameFlow.collectAsStateWithLifecycle()
            val isReachable by plugin.device.isReachableFlow.collectAsStateWithLifecycle()
            val browseState by plugin.browseState.collectAsStateWithLifecycle()
            val transfer by plugin.transferState.collectAsStateWithLifecycle()

            LaptopFilesScreen(
                deviceName = deviceName,
                isReachable = isReachable,
                browseState = browseState,
                transfer = transfer,
                isMetered = { plugin.isActiveNetworkMetered() },
                onOpenRoot = { plugin.openFolder(it, "") },
                onOpenFolder = { root, path -> plugin.openFolder(root, path) },
                onGoUp = { plugin.goUp() },
                onRefresh = { plugin.refresh() },
                onFetchSingle = { rootId, path, entry ->
                    plugin.enqueue(rootId, path, entry.size, entry.modified)
                },
                onFetchMultiple = { rootId, entries ->
                    plugin.enqueueAll(rootId, entries)
                },
                onCancelTransfer = { plugin.cancelTransfer(it) },
                onRetryFailed = { plugin.retryLastFailed() },
                onDismissTransfer = { plugin.dismissTransferBanner() },
                onOpenDownloaded = { uri, fileName -> openFile(uri, fileName) },
                onFinish = { finish() },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!::plugin.isInitialized) return
        val newDeviceId = intent.getStringExtra(EXTRA_DEVICE_ID)
        if (newDeviceId != null && newDeviceId != plugin.device.deviceId) {
            setIntent(intent)
            recreate()
        }
    }

    override fun onStart() {
        super.onStart()
        if (::plugin.isInitialized) plugin.setActivityVisible(true)
    }

    override fun onStop() {
        if (::plugin.isInitialized) plugin.setActivityVisible(false)
        super.onStop()
    }

    private fun openFile(uri: Uri, fileName: String) {
        val mimeType = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(fileName.substringAfterLast('.', "").lowercase())
            ?: "*/*"
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(viewIntent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.laptopfiles_no_app_to_open, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val EXTRA_DEVICE_ID = "deviceId"

        fun open(from: Context, deviceId: String) {
            from.startActivity(Intent(from, LaptopFilesActivity::class.java).putExtra(EXTRA_DEVICE_ID, deviceId))
        }
    }
}
