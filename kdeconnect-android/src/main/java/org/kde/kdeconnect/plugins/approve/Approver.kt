/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import org.kde.kdeconnect_tp.R
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.security.Signature
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** One request on screen. Whoever calls [finish] first decides it. */
class Pending(val bytes: ByteArray) {
    val json = JSONObject(String(bytes))
    val shown = CountDownLatch(1)
    private val done = CountDownLatch(1)
    private val answer = AtomicReference<JSONObject?>()
    @Volatile var onEnd: (() -> Unit)? = null

    fun approve(unlocked: Signature) =
        finish(JSONObject().put("t", "approve").put("sig", b64(Keys.sign(unlocked, bytes))))

    fun deny(why: String) = finish(JSONObject().put("t", "deny").put("why", why))

    private fun finish(result: JSONObject) {
        if (answer.compareAndSet(null, result)) {
            done.countDown()
            onEnd?.invoke()
        }
    }

    fun await(seconds: Long): JSONObject {
        if (!done.await(seconds, TimeUnit.SECONDS)) deny("timeout")
        return answer.get()!!
    }

    companion object {
        /** At most one request is on screen at a time. */
        val current = AtomicReference<Pending?>()
    }
}

fun b64(b: ByteArray): String = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

/** A byte stream from the laptop: a direct socket, or a session relayed by the KDE Connect link. */
interface Wire : Closeable {
    val input: InputStream
    val output: OutputStream

    /** Whether the laptop is beside this phone right now. */
    fun isNear(): Boolean

    /** From here on a silent laptop is normal, because a person is deciding. */
    fun waitForPerson()
}

/** Answers approval requests, whichever way they arrive. */
class Approver(private val context: Context) {
    private val slots = Semaphore(4)
    private val notifications get() = context.getSystemService(NotificationManager::class.java)

    /** Takes ownership of [wire]. */
    fun handle(wire: Wire) {
        if (!slots.tryAcquire()) {
            wire.close()
            return
        }
        thread(name = "approve") {
            val awake = context.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "remoteitup:approve")
            awake.acquire(60_000)
            try {
                wire.use { serve(it) }
            } catch (e: Exception) {
                Log.i(TAG, "connection ended: ${e.javaClass.simpleName}")
            } finally {
                if (awake.isHeld) awake.release()
                slots.release()
            }
        }
    }

    private fun serve(wire: Wire) {
        val channel = Channel(wire.input, wire.output, Keys.channel ?: return)
        while (true) {
            // Decryption fails for anyone who is not the paired laptop.
            val bytes = channel.receive()
            when (JSONObject(String(bytes)).getString("t")) {
                "ping" -> channel.send(JSONObject().put("t", "pong").toString().toByteArray())
                "pair" -> channel.send(
                    JSONObject().put("t", "pub").put("pub", b64(Keys.publicKey ?: return))
                        .put("name", Settings.Global.getString(context.contentResolver, "device_name") ?: Build.MODEL)
                        .toString().toByteArray(),
                )
                "auth" -> {
                    channel.send(ask(wire, channel, Pending(bytes)).toString().toByteArray())
                    return
                }
                else -> return
            }
        }
    }

    private fun ask(wire: Wire, channel: Channel, pending: Pending): JSONObject {
        if (needsNear(pending.json) && !wire.isNear()) return JSONObject().put("t", "deny").put("why", "far")
        if (!Pending.current.compareAndSet(null, pending)) return JSONObject().put("t", "deny").put("why", "busy")
        try {
            if (!Settings.canDrawOverlays(context) && !notifications.areNotificationsEnabled()) {
                return JSONObject().put("t", "deny").put("why", "noui")
            }
            wire.waitForPerson()
            // If sudo is cancelled on the laptop, take the prompt away.
            thread(name = "approve-hangup") {
                channel.awaitHangup()
                pending.deny("cancelled")
            }
            channel.send("""{"t":"shown"}""".toByteArray())
            show(pending)
            return pending.await(45)
        } finally {
            Pending.current.set(null)
            notifications.cancel(NOTIFICATION_ID)
        }
    }

    private fun show(pending: Pending) {
        val open = Intent(context, ApproveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Settings.canDrawOverlays(context)) {
            context.startActivity(open)
            if (pending.shown.await(1500, TimeUnit.MILLISECONDS)) return
        }
        val tap = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Fingerprint requests", NotificationManager.IMPORTANCE_HIGH),
        )
        val host = pending.json.optString("host")
        val title = if (pending.json.optString("service") == "unlock") "Unlock $host?" else "$host wants sudo"
        val n = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText("Tap to review")
            .setCategory(Notification.CATEGORY_CALL)
            .setContentIntent(tap)
            .setFullScreenIntent(tap, true)
            .setAutoCancel(true)
            .build()
        notifications.notify(NOTIFICATION_ID, n)
    }

    companion object {
        const val TAG = "KDE/Approve"

        /** Only opening the lock screen may be asked for from farther away. */
        internal fun needsNear(request: JSONObject) = request.optString("service") != "unlock"

        private const val CHANNEL_ID = "approve"
        private const val NOTIFICATION_ID = 0x5D0
    }
}
