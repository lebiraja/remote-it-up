/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.util.Base64
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.helpers.security.SslHelper
import org.kde.kdeconnect.plugins.power.PowerPlugin
import org.kde.kdeconnect_tp.BuildConfig
import org.kde.kdeconnect_tp.R

/** The laptop's screen, full size. Leaving it ends the session. */
class LaptopScreenActivity : ComponentActivity() {
    private lateinit var plugin: LaptopScreenPlugin
    private lateinit var screen: ScreenView
    private val session get() = plugin.session
    private var prompt: CancellationSignal? = null
    private var lastBack = 0L

    private var keyboard by mutableStateOf(false)
    private var crowded by mutableStateOf(false)
    private var onlyLook by mutableStateOf(false)
    private var asTouchpad by mutableStateOf(false)

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = finish()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val found = KdeConnect.getInstance().getDevicePlugin<LaptopScreenPlugin>(intent.getStringExtra(DEVICE_ID))
        if (found == null) {
            finish()
            return
        }
        plugin = found
        // Passwords may be on it. Tests need pictures, so not in debug builds.
        if (!BuildConfig.DEBUG) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.setHideOverlayWindows(true)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).run {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        screen = ScreenView(this, plugin::after)
        screen.onCrowded = { crowded = it }
        asTouchpad = plugin.preferences.getBoolean(TOUCHPAD, false)
        screen.asTouchpad = asTouchpad
        setContent {
            LaptopScreenUi(screen, session, plugin.device.name, BarState(keyboard, onlyLook, asTouchpad, crowded), ::press, ::help)
        }
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { view, insets ->
            keyboard = insets.isVisible(WindowInsetsCompat.Type.ime())
            val above = if (keyboard) KEYS_HEIGHT_DP * resources.displayMetrics.density else 0f
            screen.setCovered(insets.getInsets(WindowInsetsCompat.Type.ime()).bottom + above.toInt())
            ViewCompat.onApplyWindowInsets(view, insets)
        }
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        onBackPressedDispatcher.addCallback(this) {
            val now = System.currentTimeMillis()
            if (session.isOver || now - lastBack < BACK_MS) {
                finish()
            } else {
                lastBack = now
                Toast.makeText(this@LaptopScreenActivity, R.string.screen_back_again, Toast.LENGTH_SHORT).show()
            }
        }
        lifecycleScope.launch { session.connection.collect { screen.connection = it as RdpConnection? } }
        lifecycleScope.launch { session.state.collect(::follow) }
        if (session.isOver) begin()
    }

    /** Opened again from the laptop's page, while this one was behind it. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!::plugin.isInitialized || intent.getStringExtra(DEVICE_ID) == plugin.device.deviceId) return
        session.stop()
        setIntent(intent)
        recreate()
    }

    private fun begin() {
        if (getSystemService(BiometricManager::class.java).canAuthenticate(BIOMETRIC_STRONG) != BiometricManager.BIOMETRIC_SUCCESS) {
            session.cannotStart(Ending.NO_FINGERPRINT)
            return
        }
        try {
            session.start(Base64.encodeToString(ScreenKey.prepare(plugin.device.deviceId), Base64.NO_WRAP))
        } catch (e: Exception) {
            Log.w(TAG, "key unusable", e)
            session.cannotStart(Ending.NO_FINGERPRINT)
        }
    }

    private fun follow(state: ScreenSession.State) {
        val live = state is ScreenSession.State.Live
        if (live) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (state is ScreenSession.State.Ended) {
            Log.i(TAG, "ended: ${state.why.code}")
            screen.showKeyboard(false)
            onlyLook = false
            screen.onlyLook = false
        }
        if (state is ScreenSession.State.Fingerprint) ask(state.challenge) else prompt?.cancel()
    }

    private fun ask(challenge: ByteArray) {
        val signature = try {
            ScreenKey.lockedSignature(plugin.device.deviceId)
        } catch (e: Exception) {
            Log.w(TAG, "key unusable", e)
            session.stop(Ending.BAD_SIGNATURE)
            return
        }
        val cancel = CancellationSignal().also { prompt = it }
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                prompt = null
                val unlocked = result.cryptoObject!!.signature!!
                try {
                    unlocked.update(ScreenKey.message(challenge, plugin.device.certificate, SslHelper.certificate))
                    session.sign(Base64.encodeToString(unlocked.sign(), Base64.NO_WRAP))
                } catch (e: Exception) {
                    Log.w(TAG, "signing failed", e)
                    session.stop(Ending.BAD_SIGNATURE)
                }
            }

            override fun onAuthenticationError(code: Int, message: CharSequence) {
                if (cancel.isCanceled) return // by us, maybe for an activity that takes over
                prompt = null
                if (session.state.value is ScreenSession.State.Fingerprint) session.stop(Ending.CANCELLED)
            }
        }
        BiometricPrompt.Builder(this)
            .setTitle(getString(R.string.screen_fingerprint_title, plugin.device.name))
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setNegativeButton(getString(R.string.cancel), mainExecutor) { _, _ -> session.stop(Ending.CANCELLED) }
            .build()
            .authenticate(BiometricPrompt.CryptoObject(signature), cancel, mainExecutor, callback)
    }

    private fun press(button: BarButton) {
        when (button) {
            BarButton.KEYBOARD -> screen.showKeyboard(!keyboard)
            BarButton.MODE -> {
                asTouchpad = !asTouchpad
                screen.asTouchpad = asTouchpad
                plugin.preferences.edit().putBoolean(TOUCHPAD, asTouchpad).apply()
            }
            BarButton.LOOK -> {
                onlyLook = !onlyLook
                screen.onlyLook = onlyLook
                if (onlyLook) screen.showKeyboard(false)
            }
            BarButton.LOCK -> plugin.device.getPlugin<PowerPlugin>()?.request(PowerPlugin.Action.LOCK)
            BarButton.END -> finish()
        }
    }

    private fun help(help: Ending.Help) = when (help) {
        Ending.Help.RETRY -> begin()
        Ending.Help.UNLOCK -> session.unlock()
        Ending.Help.CLOSE -> finish()
    }

    override fun onStart() {
        super.onStart()
        if (::plugin.isInitialized) session.foreground()
    }

    override fun onPause() {
        if (::screen.isInitialized) screen.release()
        super.onPause()
    }

    override fun onStop() {
        if (::plugin.isInitialized && !isFinishing) session.background()
        super.onStop()
    }

    override fun onDestroy() {
        if (::screen.isInitialized) {
            unregisterReceiver(screenOff)
            prompt?.cancel()
            screen.connection = null
            if (isFinishing) session.stop()
        }
        super.onDestroy()
    }

    companion object {
        const val KEYS_HEIGHT_DP = 52
        private const val DEVICE_ID = "deviceId"
        private const val TOUCHPAD = "touchpad"
        private const val BACK_MS = 2500L
        private const val TAG = "KDE/LaptopScreen"

        fun open(from: Context, deviceId: String) =
            from.startActivity(Intent(from, LaptopScreenActivity::class.java).putExtra(DEVICE_ID, deviceId))
    }
}
