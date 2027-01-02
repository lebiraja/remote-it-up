/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.away

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricPrompt
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.CancellationSignal
import android.util.Base64
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.away.AwayState.Check
import org.kde.kdeconnect.away.AwayState.Line
import org.kde.kdeconnect.away.AwayState.Place
import org.kde.kdeconnect.away.AwayState.Problem
import org.kde.kdeconnect.away.AwayState.Setup
import org.kde.kdeconnect.helpers.DeviceHelper
import org.kde.kdeconnect.helpers.TrustedDevices
import org.kde.kdeconnect.helpers.security.RsaHelper
import org.kde.kdeconnect.helpers.security.SslHelper
import org.kde.kdeconnect.plugins.approve.Proximity
import org.kde.kdeconnect_tp.R
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.InetSocketAddress
import java.security.Signature
import java.time.Duration

/**
 * Away on this phone: the setup, the call, the fingerprint and the page's state. Nothing of it runs
 * until Lebi presses Connect. One laptop can be reached this way.
 */
internal class AwayManager private constructor(private val context: Context) : AwayActions {
    private val settings = AwaySettings(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(AwayState(""))
    override val state: StateFlow<AwayState> = _state.asStateFlow()

    @Volatile var provider: AwayLinkProvider? = null

    // All below: only while holding this object's lock
    private var carrier: Carrier? = null
    private var link: AwayLink? = null
    private var unlocked: Signature? = null
    private var opened = false // during this call, so it may return without a finger after a cut
    private var asked: String? = null // the laptop that Lebi is setting up right now
    private var page = WeakReference<FragmentActivity>(null)
    private var prompt: CancellationSignal? = null
    private var unused: Job? = null
    private var roaming: Roaming? = null

    // --- The page

    /** Keeps the state fresh while the page is on the screen. */
    suspend fun show(activity: FragmentActivity, device: Device) = coroutineScope {
        synchronized(this@AwayManager) { page = WeakReference(activity) }
        launch {
            device.linkNamesFlow.collect {
                withContext(Dispatchers.IO) { refresh(device) }
                askForCertificate(device)
            }
        }
        while (isActive) {
            val mux = synchronized(this@AwayManager) { carrier?.mux }
            _state.update { it.copy(delayMs = mux?.delay?.takeIf { ms -> ms > 0 }, bytes = mux?.bytes ?: it.bytes) }
            delay(2000)
        }
    }

    private fun refresh(device: Device) {
        val mine = settings.laptop == device.deviceId
        val setup = when {
            !mine || !device.isPaired || settings.host == null || !AwayKeys.exist -> Setup.NONE
            certificate() == null -> Setup.WAITING_FOR_CERTIFICATE
            else -> Setup.READY
        }
        val names = device.linkNamesFlow.value
        val place = when {
            Proximity.ofDevice(context, device) -> Place.DESK
            isNear(device) -> Place.SAME_NETWORK
            AwayLinkProvider.NAME in names || _state.value.line == Line.CONNECTED -> Place.AWAY
            else -> Place.NOWHERE
        }
        _state.update {
            // What was learned about one laptop does not belong to another
            val before = if (it.laptopName == device.name) it else AwayState(device.name)
            before.copy(
                setup = setup,
                place = place,
                lastSeen = settings.lastSeen.takeIf { at -> mine && at > 0 },
                goodbye = settings.goodbye.takeIf { mine && !isNear(device) },
            )
        }
    }

    private fun certificate() = settings.certificate?.let(AwayKeys::parse)

    /** On Wi-Fi or Bluetooth, so not through the relay */
    private fun isNear(device: Device) = device.linkNamesFlow.value.any { it != AwayLinkProvider.NAME }

    private fun toast(@StringRes text: Int, vararg args: Any) {
        scope.launch(Dispatchers.Main) { Toast.makeText(context, context.getString(text, *args), Toast.LENGTH_LONG).show() }
    }

    // --- Setup, only near the laptop

    override fun setUp(activity: FragmentActivity) {
        val device = shown(activity) ?: return
        if (!isNear(device)) return toast(R.string.away_detail_near_to_set_up, device.name)
        hangUp()
        scope.launch {
            try {
                // Refused at the door: that certificate is dead. The laptop has to ask its owner again too.
                AwayKeys.prepare(anew = _state.value.problem == Problem.NOT_ALLOWED)
                synchronized(this@AwayManager) { asked = device.deviceId }
                enroll(device)
            } catch (e: Exception) {
                Log.w(TAG, "no keys", e)
                toast(R.string.away_setup_no_fingerprint)
            }
        }
    }

    private fun enroll(device: Device) {
        device.sendPacket(
            NetworkPacket(AwayLink.PACKET_TYPE_AWAY_REQUEST).also {
                it["action"] = "enroll"
                it["key"] = AwayKeys.permission
                it["csr"] = AwayKeys.request()
            },
        )
    }

    /** Lebi signs the certificate later, at the laptop. So the phone asks when it is near again. */
    fun askForCertificate(device: Device) {
        if (settings.laptop != device.deviceId || !isNear(device)) return
        scope.launch { if (AwayKeys.exist && certificate() == null) enroll(device) }
    }

    /** From the laptop over Wi-Fi or Bluetooth. */
    fun onNear(device: Device, np: NetworkPacket) {
        if (np.type == AwayLink.PACKET_TYPE_LAPTOP) {
            if (settings.laptop == device.deviceId) onLaptop(np)
            return
        }
        val mine = synchronized(this) { asked == device.deviceId }
        val waiting = settings.laptop == device.deviceId && certificate() == null
        when (np.getString("state")) {
            "question" -> if (mine) toast(R.string.away_setup_question, device.name)
            "setup" -> if (mine || waiting) {
                val host = np.getString("host")
                if (!HOST.matches(host)) return
                settings.host = host
                settings.certificate = np.getString("certificate").ifEmpty { null }
                if (mine) {
                    settings.laptop = device.deviceId
                    settings.goodbye = null
                    _state.update { it.copy(problem = null) }
                }
                synchronized(this) { asked = null }
                refresh(device)
            }
            "closed" -> if (mine || waiting) {
                synchronized(this) { asked = null }
                if (waiting) settings.clear()
                refresh(device)
                when (np.getString("reason")) {
                    "declined" -> toast(R.string.away_setup_declined, device.name)
                    "not-set-up" -> toast(R.string.away_setup_not_prepared, device.name)
                    else -> toast(R.string.away_setup_failed, device.name)
                }
            }
            "checks" -> onChecks(device, np)
        }
    }

    /** The pairing is gone, and everything here hangs on it. */
    fun forget(deviceId: String) {
        if (settings.laptop != deviceId) return
        hangUp()
        settings.clear()
        AwayKeys.forget()
        _state.update { AwayState(it.laptopName) }
    }

    // --- Ready to leave

    override fun check() {
        val device = synchronized(this) { page.get() }?.let(::shown) ?: return
        if (!isNear(device)) return toast(R.string.away_checks_near, device.name)
        _state.update { it.copy(checks = Check.Id.entries.map { id -> Check(id, null) }) }
        device.sendPacket(NetworkPacket(AwayLink.PACKET_TYPE_AWAY_REQUEST).also { it["action"] = "checks" })
        scope.launch {
            delay(10_000)
            _state.update { now -> if (now.checks?.any { it.ok == null } == true) now.copy(checks = null) else now }
        }
    }

    private fun onChecks(device: Device, np: NetworkPacket) {
        val said = np.getJsonArray("checks")?.associate {
            it.jsonObject["id"]?.jsonPrimitive?.contentOrNull to it.jsonObject["ok"]?.jsonPrimitive?.booleanOrNull
        }.orEmpty()
        val hotspot = Proximity.isOwnHotspot(context, device.lanLocalAddress)
        _state.update {
            if (it.checks == null) return@update it
            it.copy(
                checks = Check.Id.entries.map { id ->
                    // What the laptop leaves out is not fine
                    Check(id, if (id == Check.Id.NOT_ON_HOTSPOT) !hotspot else said[id.name.lowercase().replace('_', '-')] ?: false)
                },
            )
        }
    }

    // --- The call

    override fun connect(activity: FragmentActivity) {
        val device = shown(activity) ?: return
        scope.launch {
            val certificate = certificate()
            val host = settings.host
            if (settings.laptop != device.deviceId || certificate == null || host == null || !device.isPaired) return@launch refresh(device)
            val laptop = TrustedDevices.getDeviceCertificate(context, device.deviceId)
            val (factory, trust) = AwayKeys.door(certificate)
            val client = OkHttpClient.Builder().sslSocketFactory(factory, trust)
                .connectionSpecs(listOf(ConnectionSpec.RESTRICTED_TLS))
                .followRedirects(false)
                .connectTimeout(Duration.ofSeconds(15))
                .build()
            val pairing = Carrier.Pairing(
                RsaHelper.getPrivateKey(context), SslHelper.certificate, laptop, DeviceHelper.getDeviceId(context), device.deviceId,
            )
            settings.goodbye = null
            _state.update { it.copy(problem = null, goodbye = null, bytes = 0, delayMs = null, open = false, checks = null) }
            val events = Events(device.deviceId, laptop)
            synchronized(this@AwayManager) {
                if (carrier != null) return@launch
                opened = false
                carrier = Carrier("wss://$host/v1", client, pairing, events, ::online).also {
                    events.carrier = it
                    it.start()
                    roaming = Roaming(it).also(Roaming::start)
                }
            }
        }
    }

    /** One call. What it says after it was replaced or ended counts no more. */
    private inner class Events(private val laptopId: String, private val certificate: java.security.cert.Certificate) : Carrier.Events {
        lateinit var carrier: Carrier
        private val current get() = synchronized(this@AwayManager) { this@AwayManager.carrier === carrier }

        override fun onLine(line: Line, problem: Problem?) {
            if (!current) return
            if (line == Line.IDLE) return end(problem = problem)
            _state.update {
                it.copy(
                    line = line,
                    problem = problem,
                    open = it.open && line == Line.CONNECTED,
                    place = if (line == Line.CONNECTED && it.place == Place.NOWHERE) Place.AWAY else it.place,
                )
            }
        }

        override fun onLinked(mux: Mux, link: Mux.Stream) {
            val own = DeviceHelper.getDeviceInfo(context).toIdentityPacket()
            own["returning"] = synchronized(this@AwayManager) { opened }
            val mine = provider?.let {
                AwayLink(context, it, Wire(carrier, mux, link), own, laptopId, certificate, { toast(R.string.away_refused) }, ::onAway)
            }
            if (mine == null || !current) return link.close()
            synchronized(this@AwayManager) { this@AwayManager.link = mine }
            mine.run()
            synchronized(this@AwayManager) { if (this@AwayManager.link === mine) this@AwayManager.link = null }
            if (current) _state.update { it.copy(open = false) }
            // The line broke: the carrier calls again. But if only this ended, the laptop wants no more.
            Thread.sleep(1000)
            if (current && carrier.mux === mux) end(problem = _state.value.problem ?: Problem.LAPTOP_SILENT)
        }

        override fun onGoodbye(why: String) {
            // "near" is no news for later: then it is on the Wi-Fi, and after that out of reach as always
            if (current) if (why == "near") end() else end(goodbye = why.take(32))
        }
    }

    private class Wire(private val carrier: Carrier, private val mux: Mux, private val stream: Mux.Stream) : AwayLink.Wire {
        override val input get() = stream.input
        override val output get() = stream.output
        override fun dial(port: Int) = mux.dial(port, Frame.Kind.BULK)
        override fun announce(port: Int, ms: Long) = carrier.announce(port, Frame.Kind.BULK, ms)
        override fun close() = stream.close()
    }

    override fun hangUp() = end()

    private fun end(problem: Problem? = null, goodbye: String? = null) {
        val (oldCarrier, oldLink) = synchronized(this) {
            val both = carrier to link
            carrier = null
            link = null
            unlocked = null
            prompt?.cancel()
            prompt = null
            unused?.cancel()
            roaming?.stop()
            roaming = null
            both
        }
        if (oldCarrier == null) return
        if (goodbye != null) {
            settings.goodbye = goodbye
            seen()
        }
        oldCarrier.stop("hung-up")
        oldLink?.disconnect()
        _state.update {
            it.copy(
                line = Line.IDLE,
                open = false,
                delayMs = null,
                problem = problem,
                goodbye = goodbye,
                place = if (it.place == Place.AWAY) Place.NOWHERE else it.place,
            )
        }
    }

    /** Only during a call. Android says at once which network it is, and then each time it takes another. */
    private inner class Roaming(private val of: Carrier) : ConnectivityManager.NetworkCallback() {
        private val manager = context.getSystemService(ConnectivityManager::class.java)
        private var now: Network? = manager.activeNetwork

        fun start() = manager.registerDefaultNetworkCallback(this)
        fun stop() = manager.unregisterNetworkCallback(this)

        override fun onAvailable(network: Network) {
            if (now != network) of.networkChanged()
            now = network
        }
    }

    private fun online(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    /** For a feature that calls a port of the laptop itself. Null unless Away is open to this laptop. */
    fun address(deviceId: String, port: Int): InetSocketAddress? {
        if (settings.laptop != deviceId || !_state.value.open) return null
        return try {
            synchronized(this) { carrier }?.mux?.address(port, Frame.Kind.LIVE)
        } catch (_: IOException) {
            null
        }
    }

    // --- What the laptop says through the relay

    private fun onAway(from: AwayLink, np: NetworkPacket) {
        if (synchronized(this) { link !== from }) return
        if (np.type == AwayLink.PACKET_TYPE_LAPTOP) return onLaptop(np)
        when (np.getString("state")) {
            "locked" -> {
                val activity = synchronized(this) { page.get() }
                if (activity != null) scope.launch(Dispatchers.Main) { ask(activity) }
            }
            "challenge" -> sign(from, np.getString("challenge"))
            "open" -> {
                synchronized(this) { opened = true }
                _state.update { it.copy(open = true, problem = null) }
                watchUse()
            }
            "closed" -> _state.update { it.copy(problem = Problem.FINGERPRINT_FAILED) }
        }
    }

    private fun onLaptop(np: NetworkPacket) {
        seen()
        val laptop = AwayState.Laptop(
            battery = np.getInt("battery", -1).takeIf { it in 0..100 },
            charging = np.getBoolean("charging", false),
            locked = np.getBoolean("locked", false),
            lidClosed = np.getBoolean("lidClosed", false),
        )
        _state.update { it.copy(laptop = laptop) }
    }

    private fun seen() {
        val now = System.currentTimeMillis()
        settings.lastSeen = now
        _state.update { it.copy(lastSeen = now) }
    }

    /** The laptop ends it too, a minute later. This spares the phone's battery when it cannot. */
    private fun watchUse() = synchronized(this) {
        unused?.cancel()
        unused = scope.launch {
            var before = 0L
            var still = 0
            while (still < UNUSED_MINUTES) {
                delay(60_000)
                val bytes = synchronized(this@AwayManager) { carrier }?.mux?.bytes ?: continue
                still = if (bytes < before || bytes - before > USE_BYTES) 0 else still + 1
                before = bytes
            }
            end(goodbye = "unused")
        }
    }

    // --- The fingerprint

    override fun open(activity: FragmentActivity) {
        if (synchronized(this) { link } == null) connect(activity) else ask(activity)
    }

    /**
     * The finger comes first and unlocks the key for one signature, then the laptop's question is
     * fetched and signed. The other way round the question could expire while Lebi looks for the sensor.
     */
    @SuppressLint("MissingPermission") // USE_BIOMETRIC is in the manifest
    private fun ask(activity: FragmentActivity) {
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return // the button stays
        val signature = try {
            AwayKeys.lockedSignature()
        } catch (e: Exception) {
            Log.w(TAG, "key unusable", e)
            return end(problem = Problem.KEY_LOST)
        }
        val cancel = CancellationSignal()
        val from = synchronized(this) {
            prompt?.cancel()
            prompt = cancel
            link
        } ?: return
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                synchronized(this@AwayManager) {
                    if (link !== from) return
                    unlocked = result.cryptoObject?.signature
                }
                scope.launch { request(from, "challenge") }
            }

            override fun onAuthenticationError(code: Int, message: CharSequence) {
                if (code == BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT || code == BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT) {
                    _state.update { it.copy(problem = Problem.FINGERPRINT_FAILED) }
                }
            }
        }
        BiometricPrompt.Builder(activity)
            .setTitle(activity.getString(R.string.away_finger_title, _state.value.laptopName))
            .setDescription(activity.getString(R.string.away_finger_text))
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setConfirmationRequired(true)
            .setNegativeButton(activity.getString(R.string.cancel), activity.mainExecutor) { _, _ -> }
            .build()
            .authenticate(BiometricPrompt.CryptoObject(signature), cancel, activity.mainExecutor, callback)
    }

    private fun sign(to: AwayLink, challenge: String) {
        val signature = synchronized(this) { unlocked.also { unlocked = null } } ?: return
        try {
            val bytes = Base64.decode(challenge, Base64.DEFAULT)
            if (bytes.size != CHALLENGE_BYTES) return
            val laptop = TrustedDevices.getDeviceCertificate(context, to.deviceId)
            signature.update(AwayKeys.message(bytes, laptop, SslHelper.certificate))
            request(to, "sign", Base64.encodeToString(signature.sign(), Base64.NO_WRAP))
        } catch (e: Exception) {
            Log.w(TAG, "signing failed", e)
            _state.update { it.copy(problem = Problem.FINGERPRINT_FAILED) }
        }
    }

    private fun request(to: AwayLink, action: String, signature: String? = null) {
        val np = NetworkPacket(AwayLink.PACKET_TYPE_AWAY_REQUEST)
        np["action"] = action
        if (signature != null) np["signature"] = signature
        try {
            to.write(np)
        } catch (e: IOException) {
            Log.i(TAG, "gone: ${e.message}")
        }
    }

    private fun shown(activity: FragmentActivity): Device? = (activity as? AwayActivity)?.let { KdeConnect.getInstance().getDevice(it.deviceId) }

    companion object {
        private const val TAG = "KDE/Away"
        private const val UNUSED_MINUTES = 10
        private const val USE_BYTES = 4096
        private const val CHALLENGE_BYTES = 32
        private val HOST = Regex("([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")

        @SuppressLint("StaticFieldLeak") // the application's context
        private var instance: AwayManager? = null

        @Synchronized
        fun of(context: Context): AwayManager = instance ?: AwayManager(context.applicationContext).also { instance = it }
    }
}
