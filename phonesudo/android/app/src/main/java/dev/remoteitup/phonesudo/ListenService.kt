// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package dev.remoteitup.phonesudo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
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

/**
 * Waits for the laptop. Idle cost is one blocked accept(): no polling, no keepalives,
 * no held wake lock and no multicast lock. A connecting laptop wakes the phone.
 */
class ListenService : Service() {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false
    private val slots = Semaphore(4)
    private var mdns: NsdManager.RegistrationListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, statusNotification())
        if (Keys.channel == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            thread(name = "accept") { listen() }
            advertise()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        server?.close()
        mdns?.let { getSystemService(NsdManager::class.java).unregisterService(it) }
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
                    acceptLoop(s)
                }
            } catch (e: Exception) {
                if (!running) return
                Log.w(TAG, "listening again in $wait ms: $e")
                Thread.sleep(wait)
                wait = (wait * 2).coerceAtMost(60_000L)
            }
        }
    }

    private fun acceptLoop(s: ServerSocket) {
        while (running) {
            val socket = s.accept()
            if (!isNearby(socket.inetAddress) || !slots.tryAcquire()) {
                socket.close()
                continue
            }
            thread(name = "laptop") {
                val awake = getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesudo:request")
                awake.acquire(60_000)
                try {
                    socket.use { serve(it) }
                } catch (e: Exception) {
                    Log.i(TAG, "connection ended: ${e.javaClass.simpleName}")
                } finally {
                    if (awake.isHeld) awake.release()
                    slots.release()
                }
            }
        }
    }

    /** Local networks and the USB cable only, never the mobile network's public side. */
    private fun isNearby(a: InetAddress) = a.isSiteLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress

    private fun serve(socket: Socket) {
        socket.soTimeout = 5_000
        socket.tcpNoDelay = true
        val channel = Channel(socket, Keys.channel ?: return)
        while (true) {
            // Decryption fails for anyone who is not the paired laptop.
            val bytes = channel.receive()
            when (JSONObject(String(bytes)).getString("t")) {
                "ping" -> channel.send(JSONObject().put("t", "pong").toString().toByteArray())
                "pair" -> channel.send(
                    JSONObject().put("t", "pub").put("pub", b64(Keys.publicKey ?: return))
                        .put("name", Settings.Global.getString(contentResolver, "device_name") ?: Build.MODEL)
                        .toString().toByteArray(),
                )
                "auth" -> {
                    channel.send(ask(channel, Pending(bytes)).toString().toByteArray())
                    return
                }
                else -> return
            }
        }
    }

    private fun ask(channel: Channel, pending: Pending): JSONObject {
        if (!Pending.current.compareAndSet(null, pending)) return JSONObject().put("t", "deny").put("why", "busy")
        try {
            if (!Settings.canDrawOverlays(this) && !getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
                return JSONObject().put("t", "deny").put("why", "noui")
            }
            channel.socket.soTimeout = 0
            noticeDeadLink(channel.socket)
            // If sudo is cancelled on the laptop, take the prompt away.
            thread(name = "hangup") {
                channel.awaitHangup()
                pending.deny("cancelled")
            }
            channel.send("""{"t":"shown"}""".toByteArray())
            show(pending)
            return pending.await(45)
        } finally {
            Pending.current.set(null)
            getSystemService(NotificationManager::class.java).cancel(2)
        }
    }

    /** If the laptop drops off the network, clear the popup instead of blocking the next request. */
    private fun noticeDeadLink(socket: Socket) {
        socket.keepAlive = true
        ParcelFileDescriptor.fromSocket(socket).use { fd ->
            // TCP_KEEPIDLE, TCP_KEEPINTVL and TCP_KEEPCNT, which Android does not name.
            for ((option, value) in listOf(4 to 3, 5 to 2, 6 to 3)) {
                Os.setsockoptInt(fd.fileDescriptor, OsConstants.IPPROTO_TCP, option, value)
            }
        }
    }

    private fun show(pending: Pending) {
        val open = Intent(this, ApproveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Settings.canDrawOverlays(this)) {
            startActivity(open)
            if (pending.shown.await(1500, TimeUnit.MILLISECONDS)) return
        }
        val tap = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, channel("requests", "Sudo requests", NotificationManager.IMPORTANCE_HIGH))
            .setSmallIcon(R.drawable.ic_prompt)
            .setContentTitle("${pending.json.optString("host")} wants sudo")
            .setContentText("Tap to review")
            .setCategory(Notification.CATEGORY_CALL)
            .setContentIntent(tap)
            .setFullScreenIntent(tap, true)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(2, n)
    }

    private fun statusNotification(): Notification {
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, channel("status", "Ready status", NotificationManager.IMPORTANCE_MIN))
            .setSmallIcon(R.drawable.ic_prompt)
            .setContentTitle("Ready for ${Keys.laptop(this) ?: "your laptop"}")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun channel(id: String, name: String, importance: Int): String {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(id, name, importance))
        return id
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
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) = Log.w(TAG, "mdns failed $e").let {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) = Unit
        }
        mdns = listener
        getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    companion object {
        private const val TAG = "phonesudo"
        const val PORT = 47123

        fun start(context: Context) {
            if (Keys.laptop(context) != null) {
                context.startForegroundService(Intent(context, ListenService::class.java))
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = ListenService.start(context)
}
