/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopfiles

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.helpers.NotificationHelper
import org.kde.kdeconnect_tp.R

class LaptopFilesCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID) ?: return
        val transferId = intent.getStringExtra(EXTRA_TRANSFER_ID) ?: return
        KdeConnect.getInstance().getDevicePlugin<LaptopFilesPlugin>(deviceId)?.cancelTransfer(transferId)
    }

    companion object {
        const val EXTRA_DEVICE_ID = "deviceId"
        const val EXTRA_TRANSFER_ID = "transferId"
    }
}

internal class LaptopFilesNotification(
    private val context: Context,
    private val deviceId: String,
    private val deviceName: String,
) {
    private val manager = NotificationManagerCompat.from(context)
    private val progressId = ("laptopfiles:progress:$deviceId").hashCode()
    private val resultId = ("laptopfiles:result:$deviceId").hashCode()

    private fun canPost(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return runCatching { context.getString(R.string.laptopfiles_cancel) }.isSuccess
    }

    private fun openPageIntent(): PendingIntent {
        val intent = Intent(context, LaptopFilesActivity::class.java).apply {
            action = "org.kde.kdeconnect.LAPTOP_FILES.$deviceId"
            putExtra(LaptopFilesActivity.EXTRA_DEVICE_ID, deviceId)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            progressId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cancelActionIntent(transferId: String): PendingIntent {
        val intent = Intent(context, LaptopFilesCancelReceiver::class.java).apply {
            action = "org.kde.kdeconnect.LAPTOP_FILES_CANCEL.$deviceId.$transferId"
            putExtra(LaptopFilesCancelReceiver.EXTRA_DEVICE_ID, deviceId)
            putExtra(LaptopFilesCancelReceiver.EXTRA_TRANSFER_ID, transferId)
        }
        return PendingIntent.getBroadcast(
            context,
            transferId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    @SuppressLint("MissingPermission")
    fun showProgress(transfer: LaptopFilesPlugin.TransferUi) {
        if (!canPost()) return

        val (percent, indeterminate, text) = when (val s = transfer.state) {
            is Fetch.State.Running -> {
                val p = if (s.size > 0L) ((s.done * 100L) / s.size).toInt().coerceIn(0, 100) else 0
                val doneStr = Formatter.formatShortFileSize(context, s.done)
                val sizeStr = Formatter.formatShortFileSize(context, s.size)
                Triple(p, s.size <= 0L, context.getString(R.string.laptopfiles_transfer_progress, p, doneStr, sizeStr))
            }
            is Fetch.State.Waiting -> {
                if (transfer.done > 0L && transfer.size > 0L) {
                    val p = ((transfer.done * 100L) / transfer.size).toInt().coerceIn(0, 100)
                    Triple(p, false, context.getString(R.string.laptopfiles_transfer_waiting_progress, p))
                } else {
                    Triple(0, true, context.getString(R.string.laptopfiles_notif_waiting, deviceName))
                }
            }
            else -> return
        }

        val notification = NotificationCompat.Builder(context, NotificationHelper.Channels.FILETRANSFER_DOWNLOAD)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(transfer.fileName)
            .setContentText(text)
            .setProgress(100, percent, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPageIntent())
            .addAction(
                R.drawable.riu_close,
                context.getString(R.string.laptopfiles_cancel),
                cancelActionIntent(transfer.id),
            )
            .build()

        manager.notify(progressId, notification)
    }

    fun cancelProgress() {
        manager.cancel(progressId)
    }

    @SuppressLint("MissingPermission")
    fun showDone(fileName: String, uri: Uri?) {
        manager.cancel(progressId)
        if (!canPost()) return

        val contentIntent = if (uri != null) {
            val mimeType = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(fileName.substringAfterLast('.', "").lowercase())
                ?: "*/*"
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            PendingIntent.getActivity(
                context,
                resultId,
                viewIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            openPageIntent()
        }

        val notification = NotificationCompat.Builder(context, NotificationHelper.Channels.FILETRANSFER_COMPLETE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(context.getString(R.string.laptopfiles_notif_done_title, fileName))
            .setContentText(context.getString(R.string.laptopfiles_transfer_done))
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(contentIntent)
            .build()

        manager.notify(resultId, notification)
    }

    @SuppressLint("MissingPermission")
    fun showFailed(fileName: String, reasonText: String) {
        manager.cancel(progressId)
        if (!canPost()) return

        val notification = NotificationCompat.Builder(context, NotificationHelper.Channels.FILETRANSFER_ERROR)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(context.getString(R.string.laptopfiles_notif_failed_title, fileName))
            .setContentText(reasonText)
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(openPageIntent())
            .build()

        manager.notify(resultId, notification)
    }
}
