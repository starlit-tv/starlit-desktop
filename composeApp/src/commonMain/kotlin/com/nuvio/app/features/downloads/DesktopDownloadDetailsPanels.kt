package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.tabular
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SwarmPanel(item: DownloadItem, stats: DownloadTransferStats?, sharedWith: Int) {
    val tokens = MaterialTheme.nuvio
    DownloadsCard(Modifier.fillMaxWidth(), padding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (stats == null) {
            Text(
                if (item.status == DownloadStatus.Downloading && !item.isQueued) stringResource(Res.string.downloads_details_connecting_swarm)
                else stringResource(Res.string.downloads_details_swarm_idle),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textSecondary,
            )
            return@DownloadsCard
        }
        val others = (stats.connectedPeers - stats.seeds).coerceAtLeast(0)
        Text(stringResource(Res.string.downloads_details_connected_peers), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape).background(tokens.colors.textPrimary.copy(alpha = 0.08f))) {
            if (stats.seeds > 0) Box(Modifier.weight(stats.seeds.toFloat()).fillMaxHeight().background(tokens.colors.accent))
            if (others > 0) Box(Modifier.weight(others.toFloat()).fillMaxHeight().background(tokens.colors.textSecondary.copy(alpha = 0.55f)))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            ChartLegend(tokens.colors.accent, stringResource(Res.string.downloads_details_label_count, stringResource(Res.string.downloads_details_seeds), stats.seeds))
            ChartLegend(tokens.colors.textSecondary.copy(alpha = 0.55f), stringResource(Res.string.downloads_details_label_count, stringResource(Res.string.downloads_details_other_peers), others))
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.colors.borderSubtle))
        FactRow(stringResource(Res.string.downloads_details_seeds), "${stats.seeds}", stringResource(Res.string.downloads_details_seeds_hint))
        FactRow(stringResource(Res.string.downloads_details_sending), "${stats.sendingPeers}", stringResource(Res.string.downloads_details_sending_hint))
        FactRow(stringResource(Res.string.downloads_details_connected), "${stats.connectedPeers}", stringResource(Res.string.downloads_details_connected_hint))
        FactRow(stringResource(Res.string.downloads_details_known), "${stats.knownPeers}", stringResource(Res.string.downloads_details_known_hint))
        FactRow(stringResource(Res.string.downloads_details_uploaded), formatDownloadBytes(stats.uploadedBytes), stringResource(Res.string.downloads_details_uploaded_hint))
        if (sharedWith > 0) {
            Text(
                stringResource(Res.string.downloads_details_shared_torrent, sharedWith),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
            )
        }
        Text(stringResource(Res.string.downloads_details_swarm_totals),
            style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
    }
}

@Composable
private fun FactRow(label: String, value: String, hint: String?) {
    val tokens = MaterialTheme.nuvio
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted) }
        }
        Text(value, style = MaterialTheme.typography.titleMedium.tabular, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun FilesPanel(item: DownloadItem, files: List<DownloadTransferFile>) {
    val tokens = MaterialTheme.nuvio
    DownloadsCard(Modifier.fillMaxWidth(), padding = PaddingValues(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
        if (files.isEmpty()) {
            Text(
                stringResource(Res.string.downloads_details_files_pending),
                modifier = Modifier.padding(20.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textSecondary,
            )
            return@DownloadsCard
        }
        val ordered = files.sortedWith(compareByDescending<DownloadTransferFile> { item.isTransferFile(it) }.thenBy { it.path.lowercase() })
        ordered.forEachIndexed { index, file ->
            if (index > 0) Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(1.dp).background(tokens.colors.borderSubtle))
            val saving = item.isTransferFile(file)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    file.path,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (saving) tokens.colors.textPrimary else tokens.colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(formatDownloadBytes(file.bytes), style = MaterialTheme.typography.bodySmall.tabular, color = tokens.colors.textMuted)
                Text(
                    if (saving) stringResource(Res.string.action_saving) else stringResource(Res.string.downloads_details_skipped),
                    modifier = Modifier.width(72.dp).clip(CircleShape)
                        .background((if (saving) tokens.colors.accent else tokens.colors.textPrimary).copy(alpha = 0.12f))
                        .padding(vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (saving) tokens.colors.accent else tokens.colors.textMuted,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

@Composable
internal fun SourcePanel(item: DownloadItem) {
    val tokens = MaterialTheme.nuvio
    val clipboard = LocalClipboardManager.current
    val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
    val rows = buildList {
        add(stringResource(Res.string.downloads_details_provider) to item.providerName)
        add(stringResource(Res.string.stream_default_name) to listOfNotNull(item.streamTitle.takeIf { it.isNotBlank() }, item.streamSubtitle?.takeIf { it.isNotBlank() })
            .joinToString("  ·  ").ifBlank { "—" })
        add(stringResource(Res.string.downloads_details_transfer) to if (item.isTorrent) stringResource(Res.string.downloads_details_p2p_transfer) else stringResource(Res.string.downloads_details_direct_download))
        if (!item.isTorrent) sourceHost(item.sourceUrl)?.let { add(stringResource(Res.string.downloads_details_host) to it) }
        add(stringResource(Res.string.downloads_details_saved_to) to (item.destinationDirectory ?: DownloadDesktopFeatures.directory() ?: "—"))
        add(stringResource(Res.string.downloads_details_file_name) to item.fileName)
        item.torrentFilename?.takeIf { it.isNotBlank() }?.let { add(stringResource(Res.string.downloads_details_torrent_file) to it) }
        if (item.isTorrent && item.torrentTrackers.isNotEmpty()) {
            add(stringResource(Res.string.downloads_details_trackers) to stringResource(Res.string.downloads_details_tracker_count, item.torrentTrackers.size))
        }
        item.sourceSelection?.let { add(stringResource(Res.string.downloads_details_preference) to selectionSummary(it)) }
        if (item.createdAtEpochMs > 0) add(stringResource(Res.string.downloads_details_added) to relativeTime(item.createdAtEpochMs, now))
        if (item.updatedAtEpochMs > 0) add(stringResource(Res.string.downloads_details_last_change) to relativeTime(item.updatedAtEpochMs, now))
    }
    DownloadsCard(Modifier.fillMaxWidth(), padding = PaddingValues(horizontal = 20.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
        rows.forEachIndexed { index, (label, value) ->
            if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.colors.borderSubtle))
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(label, modifier = Modifier.width(160.dp), style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textMuted)
                Text(value, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        item.torrentHash?.let { hash ->
            Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.colors.borderSubtle))
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.downloads_details_info_hash), modifier = Modifier.width(160.dp), style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textMuted)
                Text(hash, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                DownloadsIconButton(Icons.Rounded.ContentCopy, stringResource(Res.string.downloads_details_copy_magnet), {
                    clipboard.setText(AnnotatedString("magnet:?xt=urn:btih:$hash"))
                })
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}


/** The host of a direct link, without credentials, path or query, which may hold access tokens. */
internal fun sourceHost(url: String): String? =
    url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
        .substringAfterLast('@').takeIf { it.isNotBlank() }

@Composable
private fun relativeTime(epochMs: Long, nowMs: Long): String {
    val seconds = ((nowMs - epochMs) / 1000).coerceAtLeast(0)
    return when {
        seconds < 60 -> stringResource(Res.string.downloads_details_just_now)
        seconds < 3600 -> stringResource(Res.string.downloads_details_minutes_ago, (seconds / 60).toInt())
        seconds < 86_400 -> stringResource(Res.string.downloads_details_hours_ago, (seconds / 3600).toInt())
        seconds < 2 * 86_400 -> stringResource(Res.string.downloads_details_yesterday)
        else -> stringResource(Res.string.downloads_details_days_ago, (seconds / 86_400).toInt())
    }
}

@Composable
private fun selectionSummary(selection: DownloadSourceSelection): String {
    val quality = when (selection.quality) {
        "Any" -> null
        "Highest" -> stringResource(Res.string.downloads_details_highest)
        else -> selection.quality
    }
    val transport = when (selection.transport) {
        "Any" -> null
        "Direct files" -> stringResource(Res.string.downloads_details_direct_files)
        "Torrents" -> stringResource(Res.string.cloud_library_type_torrents)
        else -> selection.transport
    }
    return listOfNotNull(quality, transport).joinToString("  ·  ").ifBlank { stringResource(Res.string.downloads_details_any_source) }
}
