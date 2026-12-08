package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/** Seconds of speed history the details chart keeps. */
internal const val DetailsHistorySeconds = 120

private enum class DetailsTab { Swarm, Files, Source }

/** One download in depth: its progress, a live speed chart, swarm figures, files and source. */
internal fun LazyListScope.desktopDownloadDetails(
    item: DownloadItem,
    allItems: List<DownloadItem>,
    canManage: Boolean,
    onPlay: (DownloadItem) -> Unit,
    onDelete: (String) -> Unit,
) {
    item(key = "details-${item.id}") {
        PageWidth { DownloadDetails(item, allItems, canManage, onPlay, onDelete) }
    }
}

@Composable
private fun DownloadDetails(
    item: DownloadItem,
    allItems: List<DownloadItem>,
    canManage: Boolean,
    onPlay: (DownloadItem) -> Unit,
    onDelete: (String) -> Unit,
) {
    val sharedWith = allItems.count {
        it.id != item.id && it.torrentHash != null && it.torrentHash == item.torrentHash &&
            it.status == DownloadStatus.Downloading && !it.isQueued
    }
    val latest by rememberUpdatedState(item)
    val shared by rememberUpdatedState(sharedWith)
    var stats by remember { mutableStateOf<DownloadTransferStats?>(null) }
    var files by remember { mutableStateOf<List<DownloadTransferFile>>(emptyList()) }
    val down = remember { mutableStateListOf<Long>() }
    val up = remember { mutableStateListOf<Long>() }
    val running = item.status == DownloadStatus.Downloading && !item.isQueued
    fun sample(downBps: Long, upBps: Long) {
        down.add(downBps); up.add(upBps)
        while (down.size > DetailsHistorySeconds) down.removeAt(0)
        while (up.size > DetailsHistorySeconds) up.removeAt(0)
    }
    // Poll only while transferring: an idle download has nothing to chart, and an endless loop would keep the UI busy.
    LaunchedEffect(running) {
        if (!running) {
            stats = null
            if (down.isNotEmpty()) sample(0L, 0L)
            return@LaunchedEffect
        }
        while (true) {
            val current = latest
            val live = if (current.isTorrent) DownloadTransferInspector.stats(current) else null
            stats = live
            if (live != null && live.files.isNotEmpty()) files = live.files
            // The engine's rate covers the whole torrent; with siblings sharing it, keep this file's own rate.
            sample(if (live != null && shared == 0) live.downloadBytesPerSecond else current.bytesPerSecond, live?.uploadBytesPerSecond ?: 0L)
            delay(1_000)
        }
    }
    var tab by remember { mutableStateOf(if (item.isTorrent) DetailsTab.Swarm else DetailsTab.Source) }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        DetailsHero(item, canManage, onPlay, onDelete)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wide = maxWidth >= 860.dp
            val chart: @Composable (Modifier) -> Unit = { modifier -> SpeedCard(item, down, up, stats, modifier) }
            val figures: @Composable (Modifier) -> Unit = { modifier -> FigureTiles(item, stats, modifier) }
            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    chart(Modifier.weight(1.45f))
                    figures(Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    chart(Modifier.fillMaxWidth())
                    figures(Modifier.fillMaxWidth())
                }
            }
        }
        val tabs = if (item.isTorrent) DetailsTab.entries else listOf(DetailsTab.Source)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            tabs.forEach { option ->
                DetailsTabChip(
                    label = when (option) {
                        DetailsTab.Files -> if (files.isEmpty()) stringResource(Res.string.cloud_library_type_files) else
                            stringResource(Res.string.downloads_details_label_count, stringResource(Res.string.cloud_library_type_files), files.size)
                        DetailsTab.Swarm -> stats?.let { stringResource(Res.string.downloads_details_label_count, stringResource(Res.string.downloads_details_swarm), it.connectedPeers) } ?: stringResource(Res.string.downloads_details_swarm)
                        DetailsTab.Source -> stringResource(Res.string.downloads_details_source)
                    },
                    selected = option == tab,
                    onClick = { tab = option },
                )
            }
        }
        when (tab) {
            DetailsTab.Swarm -> SwarmPanel(item, stats, sharedWith)
            DetailsTab.Files -> FilesPanel(item, files)
            DetailsTab.Source -> SourcePanel(item)
        }
    }
}

@Composable
private fun DetailsTabChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Text(
        label,
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) tokens.colors.textPrimary else Color.Transparent)
            .border(1.dp, if (selected) Color.Transparent else tokens.colors.borderSubtle, CircleShape)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
        style = MaterialTheme.typography.labelLarge,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        color = if (selected) tokens.colors.background else tokens.colors.textSecondary,
    )
}
