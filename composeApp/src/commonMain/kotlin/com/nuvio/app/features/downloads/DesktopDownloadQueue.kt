package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Spa
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.Menu
import com.nuvio.app.core.ui.MenuItem
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.tabular
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/** Below this width rows drop their artwork so the titles and controls keep room. */
private val CompactRowWidth = 640.dp

/** One transfer: artwork, status, progress, live figures and its actions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QueueCard(
    item: DownloadItem,
    queuePosition: Int?,
    sharedWith: Int,
    selected: Boolean,
    onToggle: () -> Unit,
    onOpenDetails: () -> Unit,
    onDelete: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val state = item.visualState()
    val failed = state == DownloadVisualState.Failed
    val selectionLabel = stringResource(Res.string.downloads_select_item, item.rowTitle())
    val live = rememberLiveTransferStats(item)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < CompactRowWidth
        DownloadsCard(
            modifier = Modifier.fillMaxWidth(),
            highlighted = selected,
            padding = PaddingValues(start = 6.dp, end = 14.dp, top = 14.dp, bottom = 14.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onToggle() },
                    modifier = Modifier.semantics { contentDescription = selectionLabel },
                    colors = downloadsCheckboxColors(),
                )
                if (!compact) {
                    Thumbnail(item.episodeThumbnail ?: item.background ?: item.poster,
                        Modifier.size(width = 176.dp, height = 99.dp).clickable(onClick = onOpenDetails)) {
                        item.episodeCode()?.let { code ->
                            Text(
                                code,
                                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).clip(RoundedCornerShape(6.dp))
                                    .background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 7.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        }
                        if (failed) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.ErrorOutline, null, tint = tokens.colors.danger, modifier = Modifier.size(28.dp))
                            }
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            item.title,
                            modifier = Modifier.weight(1f, fill = false).clickable(onClick = onOpenDetails),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        DownloadStatusPill(item)
                    }
                    item.episodeLine()?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    val sizeKnown = item.totalBytes != null && item.totalBytes > 0L
                    if (!failed && !item.isQueued && sizeKnown) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            DownloadsProgressTrack(item.progressFraction, state.color(), Modifier.weight(1f))
                            Text(
                                "${(item.progressFraction * 100).toInt()}%",
                                style = MaterialTheme.typography.labelLarge.tabular,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.widthIn(min = 40.dp),
                                textAlign = TextAlign.End,
                            )
                        }
                    }
                    if (failed) {
                        Text(
                            item.errorMessage?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.download_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.colors.danger,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            QueueFacts(item, queuePosition, live, sharedWith)
                        }
                    }
                }
                if (!compact) QueueActions(item, onOpenDetails, onDelete)
            }
            if (compact) {
                Row(Modifier.padding(start = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QueueActions(item, onOpenDetails, onDelete)
                }
            }
        }
    }
}

@Composable
private fun QueueFacts(item: DownloadItem, queuePosition: Int?, live: DownloadTransferStats?, sharedWith: Int) {
    val tokens = MaterialTheme.nuvio
    val total = item.totalBytes?.takeIf { it > 0L }
    when {
        item.isQueued -> DownloadFactChip(
            queuePositionLabel(queuePosition), Icons.Rounded.Schedule)
        item.visualState() == DownloadVisualState.Starting -> DownloadFactChip(startingPhaseLabel(item), Icons.Rounded.Schedule)
        else -> {
            DownloadFactChip(
                if (total != null) "${formatDownloadBytes(item.downloadedBytes)} / ${formatDownloadBytes(total)}"
                else formatDownloadBytes(item.downloadedBytes),
            )
            if (item.status == DownloadStatus.Downloading) {
                DownloadFactChip(formatDownloadRate(item.bytesPerSecond), Icons.Rounded.ArrowDownward, tokens.colors.accent)
                downloadTimeLeft(item)?.let { DownloadFactChip(stringResource(Res.string.downloads_desktop_time_left_format, it), Icons.Rounded.Schedule) }
            }
            if (live != null) {
                // Swarm figures belong to the torrent, which other episodes of a season pack may share.
                if (sharedWith == 0 && live.uploadBytesPerSecond > 0) {
                    DownloadFactChip(formatDownloadRate(live.uploadBytesPerSecond), Icons.Rounded.ArrowUpward, tokens.colors.warning)
                }
                DownloadFactChip(stringResource(Res.string.remote_source_seeders, live.seeds), Icons.Rounded.Spa)
                DownloadFactChip(stringResource(Res.string.remote_source_peers, live.connectedPeers), Icons.Rounded.People)
            } else if (item.isTorrent && item.status == DownloadStatus.Downloading) {
                DownloadFactChip("P2P")
            }
        }
    }
}

@Composable
private fun QueueActions(item: DownloadItem, onOpenDetails: () -> Unit, onDelete: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    var menuOpen by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        when (item.status) {
            DownloadStatus.Downloading -> DownloadsIconButton(Icons.Rounded.Pause, stringResource(Res.string.compose_action_pause),
                { DownloadsRepository.pauseDownload(item.id) })
            DownloadStatus.Paused -> DownloadsIconButton(Icons.Rounded.PlayArrow, stringResource(Res.string.action_resume),
                { DownloadsRepository.resumeDownload(item.id) })
            DownloadStatus.Failed -> DownloadsIconButton(Icons.Rounded.Refresh, stringResource(Res.string.action_retry),
                { DownloadsRepository.retryDownload(item.id) })
            DownloadStatus.Completed -> Unit
        }
        DownloadsPillButton(stringResource(Res.string.settings_meta_details), Icons.Rounded.ChevronRight, onOpenDetails)
        Box {
            DownloadsIconButton(Icons.Rounded.MoreHoriz, stringResource(Res.string.details_actions_menu_label), { menuOpen = true }, tint = tokens.colors.textSecondary)
            Menu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                MenuItem(stringResource(Res.string.downloads_desktop_details_menu), onClick = { menuOpen = false; onOpenDetails() })
                when (item.status) {
                    DownloadStatus.Downloading -> MenuItem(stringResource(Res.string.compose_action_pause),
                        onClick = { menuOpen = false; DownloadsRepository.pauseDownload(item.id) })
                    DownloadStatus.Paused -> MenuItem(stringResource(Res.string.action_resume),
                        onClick = { menuOpen = false; DownloadsRepository.resumeDownload(item.id) })
                    DownloadStatus.Failed -> MenuItem(stringResource(Res.string.action_retry),
                        onClick = { menuOpen = false; DownloadsRepository.retryDownload(item.id) })
                    DownloadStatus.Completed -> Unit
                }
                item.torrentHash?.let { hash ->
                    MenuItem(stringResource(Res.string.downloads_desktop_copy_magnet), onClick = {
                        menuOpen = false
                        clipboard.setText(AnnotatedString("magnet:?xt=urn:btih:$hash"))
                    })
                }
                MenuItem(stringResource(Res.string.action_remove), onClick = { menuOpen = false; onDelete() })
            }
        }
    }
}

/** Live swarm figures for a running P2P transfer, refreshed every two seconds while it is on screen. */
@Composable
internal fun rememberLiveTransferStats(item: DownloadItem, periodMs: Long = 2_000L): DownloadTransferStats? {
    val live = item.isTorrent && item.status == DownloadStatus.Downloading && !item.isQueued
    val stats by produceState<DownloadTransferStats?>(null, item.id, item.torrentHash, live) {
        if (!live) {
            value = null
            return@produceState
        }
        while (true) {
            value = DownloadTransferInspector.stats(item)
            delay(periodMs)
        }
    }
    return stats
}
