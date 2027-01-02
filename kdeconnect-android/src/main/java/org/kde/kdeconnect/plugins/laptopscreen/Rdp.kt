/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import android.view.Surface

/** libriurdp.so, built by rdp/build.sh. A handle is valid until [close], and only one thread at a time may use it. */
internal object Rdp {
    init {
        System.loadLibrary("riurdp")
    }

    /** Called on the connection's own thread. */
    interface Listener {
        fun onSize(width: Int, height: Int)
        fun onPicture(width: Int, height: Int)
        fun onEnd(reason: Int, unused: Int)

        /** About once a second while pictures come: how much came, and 1 if the line is too slow for all of them. */
        fun onLine(bytes: Int, slow: Int)
    }

    // Keep in sync with riu_rdp.c
    const val END_LOST = 0
    const val END_CERTIFICATE = 1
    const val END_LOGIN = 2
    const val END_CLOSED = 3
    const val KIND_TOUCH = 0
    const val KIND_MOUSE = 1
    const val KIND_KEY = 2
    const val KIND_UNICODE = 3
    const val KIND_WATCH = 4
    const val KIND_SAVE = 6

    /** Connects to the unix socket at [socketPath] and accepts only the certificate with this SHA-256 (hex). */
    external fun open(home: String, socketPath: String, user: String, password: String, fingerprint: String, width: Int, height: Int, listener: Listener): Long
    external fun surface(handle: Long, surface: Surface?)
    external fun send(handle: Long, kind: Int, a: Int, b: Int, x: Int, y: Int)
    external fun close(handle: Long)
}
