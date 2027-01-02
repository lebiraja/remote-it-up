/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopfiles

import android.content.Context
import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.kde.kdeconnect.plugins.laptopfiles.LaptopFilesPlugin.BrowseState
import org.kde.kdeconnect.plugins.laptopfiles.LaptopFilesPlugin.EntryItem
import org.kde.kdeconnect.plugins.laptopfiles.LaptopFilesPlugin.RootItem
import org.kde.kdeconnect.plugins.laptopfiles.LaptopFilesPlugin.TransferUi
import org.kde.kdeconnect.ui.compose.KdeTheme
import org.kde.kdeconnect.ui.compose.PlexMono
import org.kde.kdeconnect_tp.R

private sealed interface PendingMetered {
    data class Single(val rootId: String, val path: String, val entry: EntryItem) : PendingMetered
    data class Batch(val rootId: String, val items: List<Pair<String, EntryItem>>, val totalSize: Long) : PendingMetered
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LaptopFilesScreen(
    deviceName: String,
    isReachable: Boolean,
    browseState: BrowseState,
    transfer: TransferUi?,
    isMetered: () -> Boolean,
    onOpenRoot: (RootItem) -> Unit,
    onOpenFolder: (RootItem, String) -> Unit,
    onGoUp: () -> Boolean,
    onRefresh: () -> Unit,
    onFetchSingle: (String, String, EntryItem) -> Unit,
    onFetchMultiple: (String, List<Pair<String, EntryItem>>) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onRetryFailed: () -> Unit,
    onDismissTransfer: () -> Unit,
    onOpenDownloaded: (Uri, String) -> Unit,
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    var selectedNames by remember { mutableStateOf(emptySet<String>()) }
    var pendingMetered by remember { mutableStateOf<PendingMetered?>(null) }

    val folderKey = (browseState as? BrowseState.Folder)?.let { "${it.root.id}:${it.path}" }
    LaunchedEffect(folderKey) {
        selectedNames = emptySet()
    }

    val navigateBack = {
        if (selectedNames.isNotEmpty()) {
            selectedNames = emptySet()
        } else if (!onGoUp()) {
            onFinish()
        }
    }

    BackHandler(onBack = navigateBack)

    fun startSingle(rootId: String, path: String, entry: EntryItem) {
        if (entry.size > LaptopFilesPlugin.METERED_WARN_BYTES && isMetered()) {
            pendingMetered = PendingMetered.Single(rootId, path, entry)
        } else {
            onFetchSingle(rootId, path, entry)
        }
    }

    fun startBatch(folder: BrowseState.Folder) {
        val chosen = folder.entries
            .filter { !it.folder && it.name in selectedNames }
            .map { entry ->
                val fullPath = if (folder.path.isEmpty()) entry.name else "${folder.path}/${entry.name}"
                fullPath to entry
            }
        selectedNames = emptySet()
        if (chosen.isEmpty()) return
        val totalBytes = chosen.sumOf { it.second.size }
        if (totalBytes > LaptopFilesPlugin.METERED_WARN_BYTES && isMetered()) {
            pendingMetered = PendingMetered.Batch(folder.root.id, chosen, totalBytes)
        } else {
            onFetchMultiple(folder.root.id, chosen)
        }
    }

    KdeTheme(context) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding(),
            topBar = {
                FilesTopBar(
                    deviceName = deviceName,
                    isReachable = isReachable,
                    browseState = browseState,
                    selectedCount = selectedNames.size,
                    onBack = navigateBack,
                    onRefresh = onRefresh,
                    onFetchSelected = {
                        val folder = browseState as? BrowseState.Folder
                        if (folder != null) startBatch(folder)
                    },
                )
            },
            bottomBar = {
                if (transfer != null) {
                    TransferBottomBar(
                        transfer = transfer,
                        onCancel = onCancelTransfer,
                        onRetry = onRetryFailed,
                        onDismiss = onDismissTransfer,
                        onOpen = onOpenDownloaded,
                    )
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when {
                    !isReachable -> NotReachableView(
                        deviceName = deviceName,
                        hasWaitingTransfer = transfer != null &&
                            (transfer.state is Fetch.State.Waiting || transfer.state is Fetch.State.Running),
                    )
                    browseState is BrowseState.Loading -> LoadingView()
                    browseState is BrowseState.Error -> ErrorView(
                        reason = browseState.reason,
                        onRetry = onRefresh,
                    )
                    browseState is BrowseState.Roots -> RootsList(
                        roots = browseState.roots,
                        onOpenRoot = onOpenRoot,
                    )
                    browseState is BrowseState.Folder -> FolderList(
                        folder = browseState,
                        selectedNames = selectedNames,
                        onTapFolder = { entry ->
                            if (selectedNames.isEmpty()) {
                                val nextPath = if (browseState.path.isEmpty()) {
                                    entry.name
                                } else {
                                    "${browseState.path}/${entry.name}"
                                }
                                onOpenFolder(browseState.root, nextPath)
                            }
                        },
                        onTapFile = { entry ->
                            if (selectedNames.isNotEmpty()) {
                                selectedNames = if (entry.name in selectedNames) {
                                    selectedNames - entry.name
                                } else {
                                    selectedNames + entry.name
                                }
                            } else {
                                val filePath = if (browseState.path.isEmpty()) {
                                    entry.name
                                } else {
                                    "${browseState.path}/${entry.name}"
                                }
                                startSingle(browseState.root.id, filePath, entry)
                            }
                        },
                        onLongPressFile = { entry ->
                            selectedNames = if (entry.name in selectedNames) {
                                selectedNames - entry.name
                            } else {
                                selectedNames + entry.name
                            }
                        },
                    )
                }
            }
        }

        val metered = pendingMetered
        if (metered != null) {
            val bytes = when (metered) {
                is PendingMetered.Single -> metered.entry.size
                is PendingMetered.Batch -> metered.totalSize
            }
            AlertDialog(
                onDismissRequest = { pendingMetered = null },
                title = { Text(stringResource(R.string.laptopfiles_metered_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.laptopfiles_metered_message,
                            Formatter.formatShortFileSize(context, bytes),
                        ),
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        when (metered) {
                            is PendingMetered.Single -> onFetchSingle(metered.rootId, metered.path, metered.entry)
                            is PendingMetered.Batch -> onFetchMultiple(metered.rootId, metered.items)
                        }
                        pendingMetered = null
                    }) {
                        Text(stringResource(R.string.laptopfiles_metered_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingMetered = null }) {
                        Text(stringResource(R.string.laptopfiles_cancel))
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilesTopBar(
    deviceName: String,
    isReachable: Boolean,
    browseState: BrowseState,
    selectedCount: Int,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onFetchSelected: () -> Unit,
) {
    if (selectedCount > 0) {
        TopAppBar(
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        painterResource(R.drawable.riu_close),
                        contentDescription = stringResource(R.string.laptopfiles_clear_selection),
                    )
                }
            },
            title = {
                Text(stringResource(R.string.laptopfiles_selected_count, selectedCount))
            },
            actions = {
                TextButton(onClick = onFetchSelected) {
                    Icon(
                        painterResource(R.drawable.riu_download),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.laptopfiles_fetch))
                }
            },
        )
        return
    }

    val (title, subtitle) = when (browseState) {
        is BrowseState.Folder -> {
            val folderTitle = if (browseState.path.isEmpty()) {
                browseState.root.name
            } else {
                browseState.path.substringAfterLast('/')
            }
            val pathSubtitle = if (browseState.path.isEmpty()) {
                deviceName
            } else {
                "${browseState.root.name} / ${browseState.path}"
            }
            folderTitle to pathSubtitle
        }
        is BrowseState.Error -> {
            val root = browseState.root
            val path = browseState.path
            if (root == null) {
                stringResource(R.string.laptopfiles_plugin) to deviceName
            } else if (path.isNullOrEmpty()) {
                root.name to deviceName
            } else {
                path.substringAfterLast('/') to "${root.name} / $path"
            }
        }
        else -> stringResource(R.string.laptopfiles_plugin) to deviceName
    }

    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.laptopfiles_back),
                )
            }
        },
        title = {
            Column {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        actions = {
            if (isReachable) {
                IconButton(onClick = onRefresh) {
                    Icon(
                        painterResource(R.drawable.riu_refresh),
                        contentDescription = stringResource(R.string.laptopfiles_refresh),
                    )
                }
            }
        },
    )
}

@Composable
private fun LoadingView() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.laptopfiles_loading),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun NotReachableView(deviceName: String, hasWaitingTransfer: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painterResource(R.drawable.riu_laptop),
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.laptopfiles_not_reachable),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(
                if (hasWaitingTransfer) {
                    R.string.laptopfiles_not_reachable_waiting
                } else {
                    R.string.laptopfiles_not_reachable_browse
                },
                deviceName,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp),
        )
    }
}

@Composable
private fun ErrorView(reason: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(LaptopFilesPlugin.errorMessageRes(reason)),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp),
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRetry) {
            Text(stringResource(R.string.laptopfiles_retry))
        }
    }
}

@Composable
private fun RootsList(roots: List<RootItem>, onOpenRoot: (RootItem) -> Unit) {
    if (roots.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.laptopfiles_no_roots),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.laptopfiles_no_roots_help),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 360.dp),
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(roots, key = { _, item -> item.id }) { _, root ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .clickable { onOpenRoot(root) },
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 60.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.riu_folder),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        root.name,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        painterResource(R.drawable.riu_chevron),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.outline,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderList(
    folder: BrowseState.Folder,
    selectedNames: Set<String>,
    onTapFolder: (EntryItem) -> Unit,
    onTapFile: (EntryItem) -> Unit,
    onLongPressFile: (EntryItem) -> Unit,
) {
    if (folder.entries.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(R.string.laptopfiles_empty_folder),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        itemsIndexed(folder.entries, key = { _, item -> "${item.folder}:${item.name}" }) { index, entry ->
            if (index > 0) {
                HorizontalDivider(
                    modifier = Modifier.padding(start = 56.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
            val selected = !entry.folder && entry.name in selectedNames
            val rowModifier = if (entry.folder) {
                Modifier
                    .fillMaxWidth()
                    .clickable { onTapFolder(entry) }
            } else {
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = { onTapFile(entry) },
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onLongPressFile(entry)
                        },
                    )
            }

            Row(
                modifier = rowModifier
                    .background(
                        if (selected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                    )
                    .heightIn(min = 60.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(
                    painterResource(
                        when {
                            selected -> R.drawable.riu_check
                            entry.folder -> R.drawable.riu_folder
                            else -> R.drawable.riu_file
                        },
                    ),
                    contentDescription = null,
                    tint = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        entry.name,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = formatEntryMeta(context, entry)
                    if (meta.isNotEmpty()) {
                        Text(
                            meta,
                            fontFamily = PlexMono,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (entry.folder) {
                    Icon(
                        painterResource(R.drawable.riu_chevron),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.outline,
                    )
                }
            }
        }
        if (folder.more) {
            item(key = "_more") {
                Text(
                    stringResource(R.string.laptopfiles_more_items),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun TransferBottomBar(
    transfer: TransferUi,
    onCancel: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onOpen: (Uri, String) -> Unit,
) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        transfer.fileName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    when (val state = transfer.state) {
                        is Fetch.State.Running -> {
                            val percent = if (state.size > 0L) {
                                ((state.done * 100L) / state.size).toInt().coerceIn(0, 100)
                            } else {
                                0
                            }
                            val doneStr = Formatter.formatShortFileSize(context, state.done)
                            val sizeStr = Formatter.formatShortFileSize(context, state.size)
                            val base = stringResource(R.string.laptopfiles_transfer_progress, percent, doneStr, sizeStr)
                            val suffix = if (transfer.queueRemaining > 0) {
                                " · " + stringResource(R.string.laptopfiles_transfer_queue_more, transfer.queueRemaining)
                            } else {
                                ""
                            }
                            Text(
                                base + suffix,
                                fontFamily = PlexMono,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        is Fetch.State.Waiting -> {
                            val waitingText = transfer.noteReason?.let {
                                stringResource(LaptopFilesPlugin.errorMessageRes(it))
                            } ?: if (transfer.done > 0L && transfer.size > 0L) {
                                val percent = ((transfer.done * 100L) / transfer.size).toInt().coerceIn(0, 100)
                                stringResource(R.string.laptopfiles_transfer_waiting_progress, percent)
                            } else {
                                stringResource(R.string.laptopfiles_transfer_waiting)
                            }
                            val suffix = if (transfer.queueRemaining > 0) {
                                " · " + stringResource(R.string.laptopfiles_transfer_queue_more, transfer.queueRemaining)
                            } else {
                                ""
                            }
                            Text(
                                waitingText + suffix,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        is Fetch.State.Done -> {
                            Text(
                                stringResource(R.string.laptopfiles_transfer_done),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        is Fetch.State.Failed -> {
                            Text(
                                stringResource(LaptopFilesPlugin.errorMessageRes(state.reason)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                when (transfer.state) {
                    is Fetch.State.Running, is Fetch.State.Waiting -> {
                        TextButton(onClick = { onCancel(transfer.id) }) {
                            Text(stringResource(R.string.laptopfiles_cancel))
                        }
                    }
                    is Fetch.State.Done -> {
                        val uri = transfer.uri
                        if (uri != null) {
                            Button(onClick = { onOpen(uri, transfer.fileName) }) {
                                Text(stringResource(R.string.laptopfiles_open))
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                painterResource(R.drawable.riu_close),
                                contentDescription = stringResource(R.string.laptopfiles_dismiss),
                            )
                        }
                    }
                    is Fetch.State.Failed -> {
                        TextButton(onClick = onRetry) {
                            Text(stringResource(R.string.laptopfiles_retry))
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                painterResource(R.drawable.riu_close),
                                contentDescription = stringResource(R.string.laptopfiles_dismiss),
                            )
                        }
                    }
                }
            }

            when (val state = transfer.state) {
                is Fetch.State.Running -> {
                    if (state.size > 0L) {
                        LinearProgressIndicator(
                            progress = { (state.done.toFloat() / state.size.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { 1f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                is Fetch.State.Waiting -> {
                    if (transfer.done > 0L && transfer.size > 0L) {
                        LinearProgressIndicator(
                            progress = { (transfer.done.toFloat() / transfer.size.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                is Fetch.State.Done, is Fetch.State.Failed -> Unit
            }
        }
    }
}

private fun formatEntryMeta(context: Context, entry: EntryItem): String {
    val date = if (entry.modified > 0L) {
        DateUtils.formatDateTime(
            context,
            entry.modified,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME,
        )
    } else {
        ""
    }
    if (entry.folder) return date
    val size = Formatter.formatShortFileSize(context, entry.size)
    return if (date.isNotEmpty()) "$size · $date" else size
}
