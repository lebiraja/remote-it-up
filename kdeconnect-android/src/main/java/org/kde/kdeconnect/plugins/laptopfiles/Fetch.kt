/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopfiles

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Holds one file transfer into a .part file, survives link breaks, and verifies size and SHA-256
 * before reporting [State.Done].
 */
class Fetch(
    val partFile: File,
    expectedSize: Long = -1L,
    modified: Long = -1L,
    private val onStateChanged: ((State) -> Unit)? = null,
) {
    sealed interface State {
        data object Waiting : State
        data class Running(val done: Long, val size: Long) : State
        data object Done : State
        data class Failed(val reason: String) : State
    }

    var expectedSize: Long = expectedSize
        private set
    var modified: Long = modified
        private set

    private var doneBytes: Long = 0L
    private val digest: MessageDigest = MessageDigest.getInstance("SHA-256")
    private var digestBytes: Long = 0L

    @Volatile
    private var cancelled: Boolean = false

    @Volatile
    var state: State = State.Waiting
        private set

    val done: Long
        get() = doneBytes

    val offset: Long
        get() = doneBytes

    init {
        if (partFile.exists()) {
            val len = partFile.length()
            if (expectedSize >= 0L && len > expectedSize) {
                partFile.delete()
                doneBytes = 0L
            } else {
                doneBytes = len
            }
        }
    }

    private fun publish(newState: State) {
        state = newState
        onStateChanged?.invoke(newState)
    }

    /** Writes incoming bytes starting at [pieceOffset], keeping the .part file if the stream breaks. */
    fun onFile(size: Long, modified: Long, pieceOffset: Long, stream: InputStream?): State {
        if (cancelled) return state
        if (state is State.Done || state is State.Failed) return state
        if (size < 0L || pieceOffset < 0L || pieceOffset > size) {
            publish(State.Failed(REASON_SIZE_MISMATCH))
            return state
        }

        if (pieceOffset == 0L) {
            resetPartFile(keepMeta = false)
            this.expectedSize = size
            this.modified = modified
        } else {
            if (this.expectedSize >= 0L && (this.expectedSize != size || this.modified != modified)) {
                // File changed without an explicit "changed" error: restart from 0 on next request.
                resetPartFile(keepMeta = false)
                publish(State.Waiting)
                return state
            }
            if (pieceOffset > doneBytes) {
                // Gap before pieceOffset; stay Waiting at current doneBytes so caller asks from there.
                publish(State.Waiting)
                return state
            }
            if (pieceOffset < doneBytes) {
                FileOutputStream(partFile, true).use { fos ->
                    fos.channel.truncate(pieceOffset)
                }
                doneBytes = pieceOffset
                digestBytes = -1L
            }
            this.expectedSize = size
            this.modified = modified
        }

        partFile.parentFile?.mkdirs()
        if (pieceOffset == 0L && !partFile.exists()) {
            partFile.createNewFile()
        }

        try {
            ensureDigest(pieceOffset)
        } catch (_: IOException) {
            publish(State.Failed(REASON_WRITE_ERROR))
            return state
        }

        publish(State.Running(doneBytes, size))

        val remaining = size - pieceOffset
        if (remaining == 0L) {
            return state
        }
        if (stream == null) {
            publish(State.Waiting)
            return state
        }

        val buffer = ByteArray(BUFFER_SIZE)
        var readFromStream = 0L
        var lastProgressMs = 0L
        var readFailed = false
        var writeFailed = false

        try {
            FileOutputStream(partFile, pieceOffset > 0L).use { fos ->
                while (readFromStream < remaining && !cancelled) {
                    val toRead = minOf(buffer.size.toLong(), remaining - readFromStream).toInt()
                    val count = try {
                        stream.read(buffer, 0, toRead)
                    } catch (_: IOException) {
                        readFailed = true
                        -1
                    }
                    if (count < 0) break
                    if (count == 0) continue

                    try {
                        fos.write(buffer, 0, count)
                    } catch (_: IOException) {
                        writeFailed = true
                        break
                    }
                    digest.update(buffer, 0, count)
                    doneBytes += count
                    digestBytes += count
                    readFromStream += count

                    val now = System.currentTimeMillis()
                    if (doneBytes == size || now - lastProgressMs >= PROGRESS_INTERVAL_MS) {
                        lastProgressMs = now
                        publish(State.Running(doneBytes, size))
                    }
                }
            }
        } catch (_: IOException) {
            writeFailed = true
        }

        if (cancelled) {
            partFile.delete()
            return state
        }
        if (writeFailed) {
            digestBytes = -1L
            publish(State.Failed(REASON_WRITE_ERROR))
            return state
        }
        if (readFailed || doneBytes < size) {
            publish(State.Waiting)
            return state
        }

        publish(State.Running(doneBytes, size))
        return state
    }

    /** Marks the transfer [State.Done] only if both byte count and whole-file SHA-256 match. */
    fun onDone(sha256Hex: String): State {
        if (cancelled) return state
        if (state is State.Done || state is State.Failed) return state

        val size = expectedSize
        if (size < 0L || doneBytes != size || !partFile.exists() || partFile.length() != size) {
            publish(State.Failed(REASON_SIZE_MISMATCH))
            return state
        }

        try {
            ensureDigest(size)
        } catch (_: IOException) {
            publish(State.Failed(REASON_WRITE_ERROR))
            return state
        }

        val actual = digest.digest().toHex()
        // digest.digest() resets the MessageDigest internally, so mark digestBytes stale.
        digestBytes = -1L
        if (actual.equals(sha256Hex.trim(), ignoreCase = true)) {
            publish(State.Done)
        } else {
            resetPartFile(keepMeta = false)
            publish(State.Failed(REASON_CHECKSUM))
        }
        return state
    }

    /** Handles a protocol error for this transfer. `changed` resets the part file to start from 0. */
    fun onError(reason: String): State {
        if (cancelled) return state
        if (state is State.Done) return state

        return if (reason == REASON_CHANGED) {
            resetPartFile(keepMeta = false)
            publish(State.Waiting)
            state
        } else {
            publish(State.Failed(reason.ifBlank { REASON_UNKNOWN }))
            state
        }
    }

    /** Called when the connection drops so a running transfer returns to [State.Waiting]. */
    fun onLinkLost() {
        if (cancelled) return
        if (state is State.Running) {
            publish(State.Waiting)
        }
    }

    fun fail(reason: String) {
        if (cancelled || state is State.Done) return
        publish(State.Failed(reason))
    }

    fun cancel() {
        cancelled = true
        partFile.delete()
    }

    /** Prepares to retry a failed transfer from the current .part file (or 0 if deleted). */
    fun retry() {
        if (cancelled || state is State.Done) return
        doneBytes = if (partFile.exists()) partFile.length() else 0L
        digestBytes = -1L
        publish(State.Waiting)
    }

    private fun resetPartFile(keepMeta: Boolean) {
        if (partFile.exists()) {
            partFile.delete()
        }
        doneBytes = 0L
        digest.reset()
        digestBytes = 0L
        if (!keepMeta) {
            expectedSize = -1L
            modified = -1L
        }
    }

    /** Reads bytes 0..[upToOffset] from [partFile] when the in-memory digest does not match it. */
    private fun ensureDigest(upToOffset: Long) {
        if (digestBytes == upToOffset) return
        digest.reset()
        digestBytes = 0L
        if (upToOffset == 0L) return

        val buffer = ByteArray(BUFFER_SIZE)
        var remaining = upToOffset
        FileInputStream(partFile).use { fis ->
            while (remaining > 0L) {
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val count = fis.read(buffer, 0, toRead)
                if (count < 0) {
                    throw IOException("Unexpected end of .part file")
                }
                digest.update(buffer, 0, count)
                digestBytes += count
                remaining -= count
            }
        }
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 100L
        private const val MAX_FILENAME_BYTES = 255

        const val REASON_NOT_FOUND = "not-found"
        const val REASON_NOT_ALLOWED = "not-allowed"
        const val REASON_CHANGED = "changed"
        const val REASON_UNREADABLE = "unreadable"
        const val REASON_BUSY = "busy"

        const val REASON_NO_SPACE = "no-space"
        const val REASON_CHECKSUM = "checksum"
        const val REASON_SIZE_MISMATCH = "size-mismatch"
        const val REASON_WRITE_ERROR = "write-error"
        const val REASON_TIMEOUT = "timeout"
        const val REASON_UNKNOWN = "unknown"

        /** Returns a safe file name built from only the last segment of [path]. */
        fun sanitizeFileName(path: String): String {
            val last = path.trimEnd('/', '\\')
                .substringAfterLast('/')
                .substringAfterLast('\\')
            val cleaned = buildString(last.length) {
                for (c in last) {
                    val bad = c.code in 0x00..0x1f || c.code == 0x7f || c in BAD_FILENAME_CHARS
                    append(if (bad) '_' else c)
                }
            }.trimEnd('.', ' ')

            val nonEmpty = if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "file" else cleaned
            return trimUtf8Bytes(nonEmpty, MAX_FILENAME_BYTES)
        }

        private fun trimUtf8Bytes(name: String, maxBytes: Int): String {
            if (name.toByteArray(StandardCharsets.UTF_8).size <= maxBytes) return name
            val dot = name.lastIndexOf('.')
            val ext = if (dot > 0 && name.length - dot <= 16) name.substring(dot) else ""
            val base = if (ext.isNotEmpty()) name.substring(0, dot) else name
            val sb = StringBuilder(base)
            while (sb.isNotEmpty() && (sb.toString() + ext).toByteArray(StandardCharsets.UTF_8).size > maxBytes) {
                sb.deleteCharAt(sb.length - 1)
            }
            return if (sb.isEmpty()) trimRawBytes(name, maxBytes) else sb.toString() + ext
        }

        private fun trimRawBytes(name: String, maxBytes: Int): String {
            val sb = StringBuilder(name)
            while (sb.isNotEmpty() && sb.toString().toByteArray(StandardCharsets.UTF_8).size > maxBytes) {
                sb.deleteCharAt(sb.length - 1)
            }
            return sb.toString().ifEmpty { "file" }
        }

        private val BAD_FILENAME_CHARS = charArrayOf('"', '*', '/', ':', '<', '>', '?', '\\', '|')

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
