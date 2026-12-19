package com.schmitzkr.grimreader.ui.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.schmitzkr.grimreader.data.DownloadManager
import com.schmitzkr.grimreader.data.DownloadState
import com.schmitzkr.grimreader.data.DownloadStatus
import com.schmitzkr.grimreader.ui.components.EmptyState
import com.schmitzkr.grimreader.ui.components.GrimCard
import com.schmitzkr.grimreader.ui.components.TransferProgressIndicator
import com.schmitzkr.grimreader.ui.components.downloadPercent
import com.schmitzkr.grimreader.ui.components.screenTitle
import com.schmitzkr.grimreader.ui.formatBytes
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class DownloadsViewModel @Inject constructor(val downloads: DownloadManager) : ViewModel()

@Composable
fun DownloadsScreen(onBack: (() -> Unit)? = null, onOpenBook: (Long) -> Unit, vm: DownloadsViewModel = hiltViewModel()) {
    val state by vm.downloads.state.collectAsStateWithLifecycle()
    val entries = state.values.sortedWith(compareBy({ !it.isActive }, { it.title.lowercase() }))
    val total = entries.filter { it.isDone }.sumOf { it.bytes }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    start = if (onBack != null) 8.dp else 16.dp,
                    end = 16.dp,
                    top = if (onBack != null) 4.dp else 12.dp,
                    bottom = 4.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            }
            Column(Modifier.weight(1f)) {
                Text("Downloads", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.screenTitle())
                Text(
                    if (entries.isEmpty()) "Nothing on this device" else "${entries.count { it.isDone }} on this device · ${formatBytes(total)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (entries.isEmpty()) {
            EmptyState("Download a book from its page to listen or read without a connection.", icon = Icons.Outlined.CloudDownload, art = true)
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 160.dp),
            ) {
                items(entries, key = { it.bookId }) { entry ->
                    DownloadRow(
                        entry = entry,
                        coverUri = if (entry.isDone) vm.downloads.localCoverUri(entry.bookId) else null,
                        onOpen = { onOpenBook(entry.bookId) },
                        onCancel = { vm.downloads.cancel(entry.bookId) },
                        onRemove = { vm.downloads.remove(entry.bookId) },
                        onRetry = { vm.downloads.download(entry.bookId) },
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(
    entry: DownloadState,
    coverUri: String?,
    onOpen: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    onRetry: () -> Unit,
) {
    var confirmRemove by remember { mutableStateOf(false) }
    if (confirmRemove) {
        RemoveDownloadDialog(entry.bytes, onConfirm = { confirmRemove = false; onRemove() }, onDismiss = { confirmRemove = false })
    }
    GrimCard(Modifier.fillMaxWidth()) {
        Column(Modifier.clickable(onClick = onOpen).padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (coverUri != null) {
                    Box(
                        Modifier
                            .size(width = 40.dp, height = 56.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    ) {
                        AsyncImage(
                            model = coverUri,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        when (entry.status) {
                            DownloadStatus.QUEUED -> "Waiting…"
                            DownloadStatus.DOWNLOADING -> downloadPercent(entry.fraction)?.let { "Downloading $it%" } ?: "Downloading…"
                            DownloadStatus.DONE -> listOf(entry.author, formatBytes(entry.bytes)).filter { it.isNotBlank() }.joinToString(" · ")
                            DownloadStatus.FAILED -> entry.error ?: "Failed"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (entry.status == DownloadStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                when (entry.status) {
                    DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Cancel") }
                    DownloadStatus.DONE -> IconButton(onClick = { confirmRemove = true }) { Icon(Icons.Rounded.Delete, "Remove download") }
                    DownloadStatus.FAILED -> {
                        IconButton(onClick = onRetry) { Icon(Icons.Rounded.Refresh, "Retry") }
                        IconButton(onClick = { confirmRemove = true }) { Icon(Icons.Rounded.Delete, "Remove") }
                    }
                }
            }
            if (entry.status == DownloadStatus.DOWNLOADING) {
                Spacer(Modifier.height(8.dp))
                TransferProgressIndicator(
                    progress = entry.fraction,
                    modifier = Modifier.fillMaxWidth().padding(end = 12.dp).height(4.dp).clip(MaterialTheme.shapes.extraSmall),
                )
            }
        }
    }
}
