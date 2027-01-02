/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopfiles

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import androidx.core.content.getSystemService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.helpers.JsonHelper.json
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.PluginFactory.LoadablePlugin
import org.kde.kdeconnect_tp.R
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.UUID

/**
 * Lets the user look through shared folders on the laptop and fetch files into Downloads,
 * resuming unfinished transfers when the link comes back.
 */
@LoadablePlugin
class LaptopFilesPlugin : Plugin() {

    data class RootItem(val id: String, val name: String)

    data class EntryItem(
        val name: String,
        val folder: Boolean,
        val size: Long,
        val modified: Long,
    )

    sealed interface BrowseState {
        data object Loading : BrowseState
        data class Roots(val roots: List<RootItem>) : BrowseState
        data class Folder(
            val root: RootItem,
            val path: String,
            val entries: List<EntryItem>,
            val more: Boolean,
        ) : BrowseState
        data class Error(
            val reason: String,
            val root: RootItem? = null,
            val path: String? = null,
        ) : BrowseState
    }

    data class TransferUi(
        val id: String,
        val root: String,
        val path: String,
        val fileName: String,
        val state: Fetch.State,
        val done: Long,
        val size: Long,
        val modified: Long,
        val queueRemaining: Int,
        val uri: Uri? = null,
        val noteReason: String? = null,
    )

    @Serializable
    private data class SavedTransfer(
        val id: String,
        val root: String,
        val path: String,
        val fileName: String,
        val expectedSize: Long,
        val modified: Long,
    )

    private class TransferItem(
        val id: String,
        val root: String,
        val path: String,
        val fileName: String,
        var fetch: Fetch,
        var uri: Uri? = null,
        var noteReason: String? = null,
        /** Tries in a row that got no further. */
        var vainTries: Int = 0,
        /** Starts from 0 because the file changed. One that never stops changing must not use up mobile data. */
        var restarts: Int = 0,
    ) {
        fun toUi(queueRemaining: Int): TransferUi = TransferUi(
            id = id,
            root = root,
            path = path,
            fileName = fileName,
            state = fetch.state,
            done = fetch.done,
            size = fetch.expectedSize,
            modified = fetch.modified,
            queueRemaining = queueRemaining,
            uri = uri,
            noteReason = noteReason,
        )

        fun toSaved(): SavedTransfer = SavedTransfer(
            id = id,
            root = root,
            path = path,
            fileName = fileName,
            expectedSize = fetch.expectedSize,
            modified = fetch.modified,
        )
    }

    override val keepAliveWhenUnreachable = true

    override val settingsScope: SettingsScope = SettingsScope.PER_DEVICE

    override val displayName: String
        get() = context.getString(R.string.laptopfiles_plugin)

    override val description: String
        get() = context.getString(R.string.laptopfiles_plugin_desc)

    override val optionalPermissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyArray()
        }

    override val supportedPacketTypes: Array<String> = arrayOf(PACKET_TYPE_FILES)
    override val outgoingPacketTypes: Array<String> = arrayOf(PACKET_TYPE_FILES_REQUEST)

    override fun getUiButtons(): List<PluginUiButton> = listOf(
        PluginUiButton(context.getString(R.string.laptopfiles_button), R.drawable.riu_folder) {
            LaptopFilesActivity.open(it, device.deviceId)
        },
    )

    private val pluginScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serialDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val _browseState = MutableStateFlow<BrowseState>(BrowseState.Loading)
    val browseState: StateFlow<BrowseState> = _browseState.asStateFlow()

    private val _transferState = MutableStateFlow<TransferUi?>(null)
    val transferState: StateFlow<TransferUi?> = _transferState.asStateFlow()

    private var targetRoot: RootItem? = null
    private var targetPath: String = ""
    private var browseSeq: Long = 0L
    private var browseTimeoutJob: Job? = null

    private val queue = ArrayDeque<TransferItem>()
    private var active: TransferItem? = null
    private var lastTerminal: TransferUi? = null
    private var queueLoaded = false
    private var resumeRetryJob: Job? = null

    @Volatile
    private var isConnected = false

    @Volatile
    private var isActivityVisible = false

    @Volatile
    private var activeFilePacket: NetworkPacket? = null

    /** Reads the file of [active], beside [serialDispatcher], so that cancelling does not wait for the end of it. */
    private var receiving: Job? = null

    private val notifier by lazy {
        LaptopFilesNotification(context, device.deviceId, device.name)
    }

    /** Overridable in unit tests. */
    @VisibleForTesting
    internal var freeSpaceBytes: () -> Long = {
        val dir = partDir().apply { mkdirs() }
        StatFs(dir.absolutePath).availableBytes
    }

    /** Overridable in unit tests. */
    @VisibleForTesting
    internal var saveToDownloads: (partFile: File, fileName: String) -> Uri = { partFile, fileName ->
        writeToMediaStoreDownloads(partFile, fileName)
    }

    /** Overridable in unit tests. */
    @VisibleForTesting
    internal var browseTimeoutMs: Long = BROWSE_TIMEOUT_MS

    /** Overridable in unit tests. */
    @VisibleForTesting
    internal var resumeRetryDelayMs: Long = RESUME_RETRY_DELAY_MS

    override fun onCreate() {
        isConnected = true
        pluginScope.launch(serialDispatcher) {
            ensureQueueLoaded()
            startNextIfIdle()
        }
        if (isActivityVisible) {
            val cur = _browseState.value
            if (cur is BrowseState.Loading || cur is BrowseState.Error) {
                refresh()
            }
        }
    }

    override fun onDestroy() {
        isConnected = false
        browseTimeoutJob?.cancel()
        resumeRetryJob?.cancel()
        activeFilePacket?.let { packet ->
            packet.cancel()
            packet.payload?.close()
        }
        activeFilePacket = null

        pluginScope.launch(serialDispatcher) {
            receiving?.join()
            val current = active
            if (current != null) {
                current.fetch.onLinkLost()
                if (current.fetch.state is Fetch.State.Waiting) {
                    if (queue.firstOrNull()?.id != current.id) {
                        queue.addFirst(current)
                    }
                    active = null
                    persistQueue()
                }
            }
            publishTransferState(notifyResult = false)
        }
    }

    override fun onDeviceUnpaired(context: Context, deviceId: String) {
        pluginScope.launch(serialDispatcher) {
            activeFilePacket?.cancel()
            activeFilePacket?.payload?.close()
            active?.fetch?.cancel()
            active = null
            for (item in queue) {
                item.fetch.cancel()
            }
            queue.clear()
            lastTerminal = null
            partDir(context, deviceId).deleteRecursively()
            if (isDeviceInitialized) {
                preferences.edit { remove(KEY_QUEUE) }
            } else {
                context.getSharedPreferences("${deviceId}_${pluginKey}_preferences", Context.MODE_PRIVATE)
                    .edit { remove(KEY_QUEUE) }
            }
        }
    }

    fun setActivityVisible(visible: Boolean) {
        isActivityVisible = visible
        if (visible) {
            notifier.cancelProgress()
        } else {
            pluginScope.launch(serialDispatcher) {
                val current = active ?: queue.firstOrNull()
                if (current != null && (current.fetch.state is Fetch.State.Running || current.fetch.state is Fetch.State.Waiting)) {
                    notifier.showProgress(current.toUi(queueSizeExcludingActive()))
                }
            }
        }
    }

    fun isActiveNetworkMetered(): Boolean {
        val cm = context.getSystemService<ConnectivityManager>() ?: return false
        return cm.isActiveNetworkMetered
    }

    fun openRoots() {
        targetRoot = null
        targetPath = ""
        _browseState.value = BrowseState.Loading
        startBrowseTimeout(null, "")
        sendRequest("roots")
    }

    fun openFolder(root: RootItem, path: String) {
        targetRoot = root
        targetPath = path
        _browseState.value = BrowseState.Loading
        startBrowseTimeout(root, path)
        sendRequest("list") {
            this["root"] = root.id
            this["path"] = path
        }
    }

    /** Moves one folder up or back to the roots page; returns false when already at roots. */
    fun goUp(): Boolean {
        val root = targetRoot ?: return false
        if (targetPath.isNotEmpty()) {
            val parent = targetPath.substringBeforeLast('/', "")
            openFolder(root, parent)
        } else {
            openRoots()
        }
        return true
    }

    fun refresh() {
        val root = targetRoot
        if (root == null) {
            openRoots()
        } else {
            openFolder(root, targetPath)
        }
    }

    fun enqueue(rootId: String, path: String, knownSize: Long = -1L, knownModified: Long = -1L): String {
        val id = UUID.randomUUID().toString()
        val fileName = Fetch.sanitizeFileName(path)
        pluginScope.launch(serialDispatcher) {
            ensureQueueLoaded()
            enqueueInternal(id, rootId, path, fileName, knownSize, knownModified)
            persistQueue()
            startNextIfIdle()
        }
        return id
    }

    fun enqueueAll(rootId: String, entries: List<Pair<String, EntryItem>>) {
        if (entries.isEmpty()) return
        pluginScope.launch(serialDispatcher) {
            ensureQueueLoaded()
            for ((path, entry) in entries) {
                if (entry.folder) continue
                val id = UUID.randomUUID().toString()
                val fileName = Fetch.sanitizeFileName(path)
                enqueueInternal(id, rootId, path, fileName, entry.size, entry.modified)
            }
            persistQueue()
            startNextIfIdle()
        }
    }

    fun cancelTransfer(transferId: String) {
        pluginScope.launch(serialDispatcher) {
            ensureQueueLoaded()
            val current = active
            if (current != null && current.id == transferId) {
                activeFilePacket?.let { packet ->
                    packet.cancel()
                    packet.payload?.close()
                }
                current.fetch.cancel()
                active = null
                if (isConnected) {
                    sendRequest("cancel") { this["transfer"] = transferId }
                }
            } else {
                val queued = queue.firstOrNull { it.id == transferId }
                if (queued != null) {
                    queued.fetch.cancel()
                    queue.remove(queued)
                    if (isConnected) {
                        sendRequest("cancel") { this["transfer"] = transferId }
                    }
                }
            }
            if (lastTerminal?.id == transferId) {
                lastTerminal = null
            }
            persistQueue()
            publishTransferState(notifyResult = false)
            startNextIfIdle()
        }
    }

    fun retryLastFailed() {
        pluginScope.launch(serialDispatcher) {
            val failed = lastTerminal ?: return@launch
            if (failed.state !is Fetch.State.Failed) return@launch
            lastTerminal = null
            val item = createTransferItem(failed.id, failed.root, failed.path, failed.fileName, failed.size, failed.modified)
            item.fetch.retry()
            queue.addLast(item)
            persistQueue()
            startNextIfIdle()
        }
    }

    fun dismissTransferBanner() {
        pluginScope.launch(serialDispatcher) {
            lastTerminal = null
            publishTransferState(notifyResult = false)
        }
    }

    override fun onPacketReceived(np: NetworkPacket): Boolean {
        if (np.type != PACKET_TYPE_FILES) return false

        when (np.getString("state")) {
            "roots" -> handleRoots(np)
            "list" -> handleList(np)
            "file" -> handleFile(np)
            "done" -> handleDone(np)
            "error" -> handleError(np)
            else -> np.payload?.close()
        }
        return true
    }

    private fun handleRoots(np: NetworkPacket) {
        val list = parseRoots(np.getJsonArray("roots"))
        if (targetRoot == null) {
            browseSeq++
            browseTimeoutJob?.cancel()
            _browseState.value = BrowseState.Roots(list)
        }
    }

    private fun handleList(np: NetworkPacket) {
        val rootId = np.getString("root")
        val path = np.getString("path")
        val expectedRoot = targetRoot ?: return
        if (expectedRoot.id != rootId || targetPath != path) return

        val entries = parseEntries(np.getJsonArray("entries"))
        val more = np.getBoolean("more", false)
        browseSeq++
        browseTimeoutJob?.cancel()
        _browseState.value = BrowseState.Folder(expectedRoot, path, entries, more)
    }

    private fun handleFile(np: NetworkPacket) {
        val transferId = np.getString("transfer")
        val size = np.getLong("size", -1L)
        val modified = np.getLong("modified", -1L)
        val offset = np.getLong("offset", 0L)

        if (transferId.isEmpty()) {
            np.payload?.close()
            return
        }

        pluginScope.launch(serialDispatcher) {
            val current = active
            if (current == null || current.id != transferId) {
                np.payload?.close()
                return@launch
            }

            val remaining = maxOf(0L, size - offset)
            if (remaining > 0L && freeSpaceBytes() < remaining) {
                np.payload?.close()
                if (isConnected) {
                    sendRequest("cancel") { this["transfer"] = transferId }
                }
                current.fetch.fail(Fetch.REASON_NO_SPACE)
                finishItemAsFailed(current)
                return@launch
            }

            current.noteReason = null
            activeFilePacket = np
            val before = current.fetch.offset
            val reading = pluginScope.async(Dispatchers.IO) {
                try {
                    current.fetch.onFile(size, modified, offset, np.payload?.inputStream)
                } finally {
                    activeFilePacket = null
                    np.payload?.close()
                }
            }
            receiving = reading
            val result = reading.await()
            if (active !== current) return@launch // cancelled or finished meanwhile
            if (current.fetch.offset > before) current.vainTries = 0

            when (result) {
                is Fetch.State.Waiting -> tryAgain(current, Fetch.REASON_UNREADABLE)
                is Fetch.State.Failed -> finishItemAsFailed(current)
                is Fetch.State.Running -> {
                    persistQueue()
                    publishTransferState(notifyResult = false)
                }
                is Fetch.State.Done -> Unit
            }
        }
    }

    private fun handleDone(np: NetworkPacket) {
        val transferId = np.getString("transfer")
        val sha256 = np.getString("sha256")
        if (transferId.isEmpty()) return

        pluginScope.launch(serialDispatcher) {
            receiving?.join()
            val current = active ?: return@launch
            if (current.id != transferId) return@launch

            val result = current.fetch.onDone(sha256)
            if (result is Fetch.State.Done) {
                try {
                    current.uri = saveToDownloads(current.fetch.partFile, current.fileName)
                    active = null
                    lastTerminal = current.toUi(queueSizeExcludingActive())
                    persistQueue()
                    publishTransferState(notifyResult = true)
                    startNextIfIdle()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to save download", e)
                    current.fetch.fail(Fetch.REASON_WRITE_ERROR)
                    finishItemAsFailed(current)
                }
            } else {
                finishItemAsFailed(current)
            }
        }
    }

    private fun handleError(np: NetworkPacket) {
        val reason = np.getString("reason").ifBlank { Fetch.REASON_UNKNOWN }
        val transferId = np.getString("transfer")

        if (transferId.isNotEmpty()) {
            if (active?.id == transferId) {
                activeFilePacket?.cancel()
                activeFilePacket?.payload?.close()
            }
            pluginScope.launch(serialDispatcher) {
                receiving?.join()
                val item = if (active?.id == transferId) active else queue.firstOrNull { it.id == transferId }
                if (item == null) return@launch

                // The laptop also says these when only the connection of the file broke, or when it has not
                // noticed yet that the last one did. What is here already stays.
                val passing = item.vainTries < MAX_VAIN_TRIES &&
                    (reason == Fetch.REASON_BUSY || (reason == Fetch.REASON_UNREADABLE && item.fetch.offset > 0))
                if (passing) item.fetch.onLinkLost()
                val result = if (passing) Fetch.State.Waiting else item.fetch.onError(reason)
                if (reason == Fetch.REASON_CHANGED && ++item.restarts > MAX_RESTARTS) {
                    item.fetch.fail(reason)
                    finishItemAsFailed(item)
                    return@launch
                }
                if (result is Fetch.State.Waiting) {
                    if (reason == Fetch.REASON_CHANGED) item.noteReason = reason // starts at 0 again
                    if (active === item) tryAgain(item, reason)
                } else {
                    if (active == item) {
                        finishItemAsFailed(item)
                    } else {
                        queue.remove(item)
                        lastTerminal = item.toUi(queueSizeExcludingActive())
                        persistQueue()
                        publishTransferState(notifyResult = true)
                    }
                }
            }
            return
        }

        val rootId = np.getString("root")
        val path = np.getString("path")
        val expectedRoot = targetRoot
        val matchesBrowse = if (expectedRoot == null) {
            rootId.isEmpty()
        } else {
            rootId.isEmpty() || (expectedRoot.id == rootId && targetPath == path)
        }
        if (matchesBrowse) {
            browseSeq++
            browseTimeoutJob?.cancel()
            _browseState.value = BrowseState.Error(reason, expectedRoot, targetPath)
        }
    }

    private fun enqueueInternal(
        id: String,
        root: String,
        path: String,
        fileName: String,
        expectedSize: Long,
        modified: Long,
    ) {
        queue.addLast(createTransferItem(id, root, path, fileName, expectedSize, modified))
    }

    private fun createTransferItem(
        id: String,
        root: String,
        path: String,
        fileName: String,
        expectedSize: Long,
        modified: Long,
    ): TransferItem {
        val partFile = File(partDir(), "$id.part")
        lateinit var item: TransferItem
        val fetch = Fetch(partFile, expectedSize, modified) {
            if (active?.id == item.id) {
                publishTransferState(notifyResult = false)
            }
        }
        item = TransferItem(id, root, path, fileName, fetch)
        return item
    }

    private fun startNextIfIdle() {
        if (!isConnected || active != null) return
        resumeRetryJob?.cancel()

        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            val remaining = if (next.fetch.expectedSize >= 0L) {
                maxOf(0L, next.fetch.expectedSize - next.fetch.offset)
            } else {
                0L
            }
            if (remaining > 0L && freeSpaceBytes() < remaining) {
                next.fetch.fail(Fetch.REASON_NO_SPACE)
                lastTerminal = next.toUi(queueSizeExcludingActive())
                persistQueue()
                publishTransferState(notifyResult = true)
                continue
            }

            active = next
            sendGetRequest(next)
            publishTransferState(notifyResult = false)
            return
        }
        publishTransferState(notifyResult = false)
    }

    private fun sendGetRequest(item: TransferItem) {
        val offset = item.fetch.offset
        sendRequest("get") {
            this["root"] = item.root
            this["path"] = item.path
            this["transfer"] = item.id
            this["offset"] = offset
            if (offset > 0L && item.fetch.expectedSize >= 0L && item.fetch.modified >= 0L) {
                this["size"] = item.fetch.expectedSize
                this["modified"] = item.fetch.modified
            }
        }
    }

    private fun finishItemAsFailed(item: TransferItem) {
        if (active == item) {
            active = null
        }
        queue.remove(item)
        lastTerminal = item.toUi(queueSizeExcludingActive())
        persistQueue()
        publishTransferState(notifyResult = true)
        startNextIfIdle()
    }

    /** Puts it back to the front of the queue, and asks again after a while that grows. */
    private fun tryAgain(item: TransferItem, reason: String) {
        if (item.vainTries >= MAX_VAIN_TRIES) {
            item.fetch.fail(reason)
            finishItemAsFailed(item)
            return
        }
        queue.addFirst(item)
        active = null
        persistQueue()
        publishTransferState(notifyResult = false)
        if (isConnected) item.vainTries++
        scheduleRetryIfStillConnected(resumeRetryDelayMs shl item.vainTries)
    }

    private fun scheduleRetryIfStillConnected(delayMs: Long) {
        resumeRetryJob?.cancel()
        if (!isConnected) return
        resumeRetryJob = pluginScope.launch(serialDispatcher) {
            delay(delayMs)
            startNextIfIdle()
        }
    }

    private fun publishTransferState(notifyResult: Boolean) {
        val remaining = queueSizeExcludingActive()
        val current = active ?: queue.firstOrNull()
        val ui = current?.toUi(remaining) ?: lastTerminal
        _transferState.value = ui

        if (isActivityVisible || ui == null) {
            notifier.cancelProgress()
            return
        }

        when (val s = ui.state) {
            is Fetch.State.Running, is Fetch.State.Waiting -> notifier.showProgress(ui)
            is Fetch.State.Done -> if (notifyResult && current == null) {
                notifier.showDone(ui.fileName, ui.uri)
            }
            is Fetch.State.Failed -> if (notifyResult) {
                val message = runCatching { context.getString(errorMessageRes(s.reason)) }.getOrDefault(s.reason)
                notifier.showFailed(ui.fileName, message)
            }
        }
    }

    private fun queueSizeExcludingActive(): Int =
        if (active != null) queue.size else maxOf(0, queue.size - 1)

    private fun startBrowseTimeout(root: RootItem?, path: String) {
        browseTimeoutJob?.cancel()
        val seq = ++browseSeq
        browseTimeoutJob = pluginScope.launch {
            delay(browseTimeoutMs)
            if (browseSeq == seq && _browseState.value is BrowseState.Loading) {
                _browseState.value = BrowseState.Error(Fetch.REASON_TIMEOUT, root, path)
            }
        }
    }

    private fun sendRequest(action: String, fill: NetworkPacket.() -> Unit = {}) {
        val np = NetworkPacket(PACKET_TYPE_FILES_REQUEST)
        np["action"] = action
        np.fill()
        device.sendPacket(np)
    }

    private fun ensureQueueLoaded() {
        if (queueLoaded) return
        queueLoaded = true
        val raw = preferences.getString(KEY_QUEUE, null) ?: return
        val saved = runCatching { json.decodeFromString<List<SavedTransfer>>(raw) }.getOrNull() ?: return
        for (entry in saved) {
            queue.addLast(
                createTransferItem(entry.id, entry.root, entry.path, entry.fileName, entry.expectedSize, entry.modified),
            )
        }
    }

    private fun persistQueue() {
        val all = buildList {
            active?.let { add(it.toSaved()) }
            for (item in queue) {
                if (item.id != active?.id) {
                    add(item.toSaved())
                }
            }
        }
        preferences.edit {
            if (all.isEmpty()) {
                remove(KEY_QUEUE)
            } else {
                putString(KEY_QUEUE, json.encodeToString(all))
            }
        }
    }

    private fun partDir(): File = partDir(context, device.deviceId)

    private fun writeToMediaStoreDownloads(partFile: File, fileName: String): Uri {
        val mimeType = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(fileName.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(partFile).use { input ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    var count: Int
                    while (input.read(buffer).also { count = it } >= 0) {
                        out.write(buffer, 0, count)
                    }
                }
            } ?: throw IOException("Could not open MediaStore output stream")

            val readyValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(uri, readyValues, null, null)
            partFile.delete()
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    companion object {
        private const val TAG = "LaptopFilesPlugin"
        const val PACKET_TYPE_FILES = "kdeconnect.remoteitup.files"
        const val PACKET_TYPE_FILES_REQUEST = "kdeconnect.remoteitup.files.request"

        const val METERED_WARN_BYTES = 20L * 1024L * 1024L
        private const val BROWSE_TIMEOUT_MS = 15_000L
        private const val RESUME_RETRY_DELAY_MS = 500L
        private const val MAX_VAIN_TRIES = 4
        private const val MAX_RESTARTS = 2
        private const val COPY_BUFFER_SIZE = 64 * 1024
        private const val KEY_QUEUE = "pending_transfers"

        private fun partDir(context: Context, deviceId: String): File {
            val safeId = deviceId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "device" }
            return File(context.filesDir, "laptopfiles/$safeId")
        }

        private fun parseRoots(array: JsonArray?): List<RootItem> {
            if (array == null) return emptyList()
            return array.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: id
                RootItem(id, name)
            }
        }

        private fun parseEntries(array: JsonArray?): List<EntryItem> {
            if (array == null) return emptyList()
            return array.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val folder = obj["folder"]?.jsonPrimitive?.booleanOrNull ?: false
                val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val modified = obj["modified"]?.jsonPrimitive?.longOrNull ?: 0L
                EntryItem(name, folder, size, modified)
            }
        }

        @StringRes
        fun errorMessageRes(reason: String): Int = when (reason) {
            Fetch.REASON_NOT_FOUND -> R.string.laptopfiles_error_not_found
            Fetch.REASON_NOT_ALLOWED -> R.string.laptopfiles_error_not_allowed
            Fetch.REASON_CHANGED -> R.string.laptopfiles_error_changed
            Fetch.REASON_UNREADABLE -> R.string.laptopfiles_error_unreadable
            Fetch.REASON_BUSY -> R.string.laptopfiles_error_busy
            Fetch.REASON_NO_SPACE -> R.string.laptopfiles_error_no_space
            Fetch.REASON_CHECKSUM -> R.string.laptopfiles_error_checksum
            Fetch.REASON_SIZE_MISMATCH -> R.string.laptopfiles_error_size_mismatch
            Fetch.REASON_WRITE_ERROR -> R.string.laptopfiles_error_write
            Fetch.REASON_TIMEOUT -> R.string.laptopfiles_error_timeout
            else -> R.string.laptopfiles_error_unknown
        }
    }
}
