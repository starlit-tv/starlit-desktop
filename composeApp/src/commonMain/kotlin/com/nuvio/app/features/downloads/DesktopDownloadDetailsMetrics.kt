package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Spa
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.tabular
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SpeedCard(item: DownloadItem, down: List<Long>, up: List<Long>, stats: DownloadTransferStats?, modifier: Modifier) {
    val tokens = MaterialTheme.nuvio
    val uploadColor = tokens.colors.warning
    DownloadsCard(modifier, padding = PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(Res.string.downloads_details_speed), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            ChartLegend(tokens.colors.accent, stringResource(Res.string.downloads_details_download_rate, formatDownloadRate(down.lastOrNull() ?: 0L)))
            if (item.isTorrent) ChartLegend(uploadColor, stringResource(Res.string.downloads_details_upload_rate, formatDownloadRate(up.lastOrNull() ?: 0L)))
        }
        val series = buildList {
            add(down.toList() to tokens.colors.accent)
            if (item.isTorrent) add(up.toList() to uploadColor)
        }
        SpeedChart(series, capacity = DetailsHistorySeconds, modifier = Modifier.fillMaxWidth().height(170.dp), gridLines = 3)
        Row {
            Text(stringResource(Res.string.downloads_details_history_start), style = MaterialTheme.typography.labelSmall, color = tokens.colors.textMuted, modifier = Modifier.weight(1f))
            val peak = down.maxOrNull() ?: 0L
            if (peak > 0) {
                Text(stringResource(Res.string.downloads_details_peak_rate, formatDownloadRate(peak)), style = MaterialTheme.typography.labelSmall, color = tokens.colors.textMuted,
                    modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            Text(stringResource(Res.string.downloads_details_now), style = MaterialTheme.typography.labelSmall, color = tokens.colors.textMuted)
        }
        if (item.status != DownloadStatus.Downloading || item.isQueued) {
            Text(stringResource(Res.string.downloads_details_chart_idle), style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted)
        } else if (item.isTorrent && stats == null) {
            Text(stringResource(Res.string.player_torrent_connecting_peers), style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
        }
    }
}

@Composable
internal fun ChartLegend(color: Color, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 12.dp, height = 3.dp).clip(CircleShape).background(color))
        Text(text, style = MaterialTheme.typography.labelMedium.tabular, color = MaterialTheme.nuvio.colors.textSecondary, maxLines = 1)
    }
}

/** Four figures beside the chart: swarm counts for torrents, transfer facts for direct links. */
@Composable
internal fun FigureTiles(item: DownloadItem, stats: DownloadTransferStats?, modifier: Modifier) {
    val idle = if (item.status == DownloadStatus.Downloading && !item.isQueued) stringResource(Res.string.downloads_details_engine_waiting) else stringResource(Res.string.downloads_details_transfer_only)
    val timeLeft = when (item.status) {
        DownloadStatus.Completed -> stringResource(Res.string.downloads_mobile_done)
        else -> downloadTimeLeft(item) ?: "—"
    }
    val tiles: List<@Composable (Modifier) -> Unit> = if (item.isTorrent) listOf(
        { m -> DownloadsStatTile(stringResource(Res.string.downloads_details_seeds), stats?.seeds?.toString() ?: "—",
            stats?.let { stringResource(Res.string.downloads_details_seed_caption, it.connectedPeers) } ?: idle, Icons.Rounded.Spa, m) },
        { m -> DownloadsStatTile(stringResource(Res.string.downloads_details_peers), stats?.connectedPeers?.toString() ?: "—",
            stats?.let { stringResource(Res.string.downloads_details_peer_caption, it.sendingPeers, it.knownPeers) } ?: idle, Icons.Rounded.People, m) },
        { m -> DownloadsStatTile(stringResource(Res.string.downloads_details_time_left), timeLeft, stringResource(Res.string.downloads_details_current_speed), Icons.Rounded.Schedule, m) },
        { m -> DownloadsStatTile(stringResource(Res.string.downloads_details_uploaded), stats?.let { formatDownloadBytes(it.uploadedBytes) } ?: "—",
            stats?.let { stringResource(Res.string.downloads_details_upload_now, formatDownloadRate(it.uploadBytesPerSecond)) } ?: idle, Icons.Rounded.ArrowUpward, m) },
    ) else listOf(
        { m -> DownloadsStatTile(stringResource(Res.string.downloads_details_speed), if (item.status == DownloadStatus.Downloading) formatDownloadRate(item.bytesPerSecond) else "—",
            stringResource(Res.string.downloads_details_average_speed), Icons.Rounded.Speed, m) },
        { m -> DownloadsStatTile(stringResource(Res.string.compose_player_downloaded), formatDownloadBytes(item.downloadedBytes),
            item.totalBytes?.takeIf { it > 0L }?.let { stringResource(Res.string.downloads_details_of_total, formatDownloadBytes(it)) } ?: stringResource(Res.string.downloads_details_unknown_size), Icons.Rounded.Download, m) },
        { m -> DownloadsStatTile(stringResource(Res.string.downloads_details_time_left), timeLeft, stringResource(Res.string.downloads_details_current_speed), Icons.Rounded.Schedule, m) },
        { m -> DownloadsStatTile(stringResource(Res.string.downloads_details_source), sourceHost(item.sourceUrl) ?: stringResource(Res.string.downloads_details_direct_link), stringResource(Res.string.downloads_details_direct_download), Icons.Rounded.Link, m) },
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        tiles.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { tile -> tile(Modifier.weight(1f)) }
            }
        }
    }
}
