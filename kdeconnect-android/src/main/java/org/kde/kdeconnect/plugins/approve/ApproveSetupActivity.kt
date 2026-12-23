/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.approve

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.view.View
import org.kde.kdeconnect.BackgroundService

/** Pairs the fingerprint with a laptop and shows whether it is ready. */
class ApproveSetupActivity : Activity() {
    private var offer: Pair<ByteArray, String>? = null
    private var problem: String? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state == null) readOffer(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readOffer(intent)
    }

    override fun onResume() {
        super.onResume()
        draw()
    }

    /** Pairing links come from `sudo phonesudo pair`. Nothing changes until Pair is tapped. */
    private fun readOffer(intent: Intent) {
        val link = intent.data?.takeIf { it.scheme == "phonesudo" && it.host == "pair" } ?: return
        val key = try {
            Base64.decode(link.getQueryParameter("k"), Base64.URL_SAFE)
        } catch (_: Exception) {
            null
        }
        if (key?.size == 32) offer = key to (link.getQueryParameter("h") ?: "laptop").take(40)
        intent.data = null
    }

    private fun draw() {
        val ui = Ui(this)
        val views = mutableListOf<View>()
        val offered = offer
        val laptop = Keys.laptop(this)
        when {
            offered != null -> {
                views += ui.text("Pair with ${offered.second}?", 30f, bold = true)
                views += ui.text(
                    "Your fingerprint on this phone will be able to approve sudo on that laptop." +
                        if (laptop != null) " This replaces the pairing with $laptop." else "",
                    17f, Ui.MUTED, 12,
                )
                problem?.let { views += ui.text(it, 16f, Ui.LIME, 16) }
                views += ui.button("Pair", 32) { accept(offered) }
                views += ui.button("Not now", 12, primary = false) { offer = null; draw() }
            }
            laptop == null -> {
                views += ui.text("No laptop yet", 30f, bold = true)
                views += ui.text("Connect this phone by cable, then run this on the laptop:", 17f, Ui.MUTED, 12)
                views += ui.code("sudo phonesudo pair", 20)
            }
            else -> {
                views += ui.text("Ready for $laptop", 30f, bold = true)
                views += ui.text("Run sudo on the laptop and the command shows up here for your fingerprint.", 17f, Ui.MUTED, 12)
                if (!Settings.canDrawOverlays(this)) {
                    views += ui.text("Requests arrive as a notification you have to tap. To open them right away, allow display over other apps.", 16f, Ui.TEXT, 32)
                    views += ui.button("Open that setting", 14) {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    }
                }
                views += ui.button("Unpair", 32, primary = false) {
                    Keys.forget(this)
                    draw()
                }
            }
        }
        ui.page(*views.toTypedArray())
    }

    private fun accept(offered: Pair<ByteArray, String>) {
        val ready = getSystemService(BiometricManager::class.java)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        problem = when (ready) {
            BiometricManager.BIOMETRIC_SUCCESS -> null
            else -> "Add a fingerprint in the phone's settings first."
        }
        if (problem == null) {
            try {
                Keys.pair(this, offered.first, offered.second)
                offer = null
                BackgroundService.Start(this)
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                }
            } catch (e: Exception) {
                problem = "Could not create the key: ${e.message}"
            }
        }
        draw()
    }
}
