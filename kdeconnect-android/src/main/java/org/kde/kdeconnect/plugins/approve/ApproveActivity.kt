/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import android.app.Activity
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.util.Log
import android.view.WindowManager

/** Raises the system fingerprint sheet over whatever is open, the lock screen included. */
class ApproveActivity : Activity() {
    private val cancel = CancellationSignal()
    private var mine: Pending? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val pending = Pending.current.get()
        if (pending == null) {
            finishAndRemoveTask()
            return
        }
        mine = pending
        // This activity is invisible: the system's fingerprint sheet is the whole UI.
        // Keep overlays from other apps off the screen while it is up.
        window.setHideOverlayWindows(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        pending.onEnd = { runOnUiThread { close() } }
        prompt(pending)
        pending.shown.countDown()
    }

    private fun prompt(pending: Pending) {
        val signature = try {
            Keys.lockedSignature()
        } catch (e: Exception) {
            Log.w("KDE/Approve", "key unusable", e)
            pending.deny("nokey")
            return
        }
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = try {
                pending.approve(result.cryptoObject!!.signature!!)
            } catch (e: Exception) {
                Log.w("KDE/Approve", "signing failed", e)
                pending.deny("nokey")
            }

            override fun onAuthenticationError(code: Int, message: CharSequence) = pending.deny(
                when (code) {
                    BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT, BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT -> "lockout"
                    else -> "user"
                },
            )
        }
        val r = pending.json
        val host = r.optString("host")
        val command = r.optString("cmd")
        val hidden = command.length - SHOWN
        BiometricPrompt.Builder(this)
            .setTitle(if (r.optString("service") == "unlock") "Unlock $host?" else "Allow sudo on $host?")
            // Say so when the command does not fit, so nothing is approved unseen.
            .setDescription(if (hidden > 0) "$hidden more characters not shown. ${command.take(SHOWN)}" else command)
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setConfirmationRequired(true)
            .setNegativeButton("Deny", mainExecutor) { _, _ -> pending.deny("user") }
            .build()
            .authenticate(BiometricPrompt.CryptoObject(signature), cancel, mainExecutor, callback)
    }

    private companion object {
        const val SHOWN = 280
    }

    private fun close() {
        if (!cancel.isCanceled) cancel.cancel()
        if (!isFinishing) finishAndRemoveTask()
    }

    override fun onDestroy() {
        // Losing the screen means "no", but only for this screen's own request:
        // a newer one may already be current by the time this runs.
        mine?.deny("closed")
        super.onDestroy()
    }
}
