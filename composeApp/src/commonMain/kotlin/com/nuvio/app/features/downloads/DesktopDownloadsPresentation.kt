package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** Widest the desktop Downloads content grows; wider windows centre it. */
private val DesktopDownloadsMaxWidth = 1280.dp

@Composable
internal fun PageWidth(content: @Composable () -> Unit) {
    // The page has no Surface of its own, so give text and icons the theme's colour here.
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.nuvio.colors.textPrimary) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = DesktopDownloadsMaxWidth).fillMaxWidth()) { content() }
        }
    }
}


@Composable
internal fun Thumbnail(art: String?, modifier: Modifier, overlay: @Composable BoxScope.() -> Unit = {}) {
    val tokens = MaterialTheme.nuvio
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(tokens.colors.textPrimary.copy(alpha = 0.06f))) {
        if (art != null) {
            NuvioAsyncImage(model = art, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(Icons.Rounded.DownloadForOffline, null, tint = tokens.colors.textMuted, modifier = Modifier.align(Alignment.Center).size(24.dp))
        }
        overlay()
    }
}

@Composable
internal fun EmptyState(title: String, message: String?) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(tokens.colors.textPrimary.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.DownloadForOffline, null, tint = tokens.colors.textMuted, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        message?.let {
            Text(it, modifier = Modifier.widthIn(max = 440.dp), style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textMuted, textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun downloadsCheckboxColors(uncheckedOnArt: Boolean = false) = MaterialTheme.nuvio.let { tokens ->
    CheckboxDefaults.colors(
        checkedColor = tokens.colors.accent,
        checkmarkColor = tokens.colors.onAccent,
        uncheckedColor = if (uncheckedOnArt) Color.White.copy(alpha = 0.85f) else tokens.colors.textMuted,
    )
}

/** A compact, localized label and count. */
@Composable
internal fun downloadCount(label: StringResource, count: Int): String =
    stringResource(Res.string.downloads_desktop_count_format, stringResource(label), count)

@Composable
internal fun queuePositionLabel(position: Int?): String =
    if (position == null || position <= 1) stringResource(Res.string.episode_status_up_next)
    else stringResource(Res.string.downloads_desktop_queue_position, position)

@Composable
internal fun startingPhaseLabel(item: DownloadItem): String =
    stringResource(if (item.phase == "Finding source") Res.string.downloads_desktop_finding_source else Res.string.remote_pc_status_connecting)

@Composable
internal fun queueSummary(active: List<DownloadItem>): String {
    val running = active.filter { it.status == DownloadStatus.Downloading && !it.isQueued }
    return listOfNotNull(
        running.size.takeIf { it > 0 }?.let { downloadCount(Res.string.downloads_desktop_downloading, it) },
        running.sumOf { it.bytesPerSecond }.takeIf { it > 0 }?.let(::formatDownloadRate),
        active.count { it.isQueued }.takeIf { it > 0 }?.let { downloadCount(Res.string.downloads_desktop_queued, it) },
        active.count { it.status == DownloadStatus.Paused }.takeIf { it > 0 }?.let { downloadCount(Res.string.downloads_mobile_paused, it) },
        active.count { it.status == DownloadStatus.Failed }.takeIf { it > 0 }?.let { downloadCount(Res.string.downloads_status_failed, it) },
    ).joinToString("  \u00b7  ")
}

/** Bytes this download takes on disk now: the whole file once finished, the partial file before. */
internal val DownloadItem.fileSize: Long
    get() = if (status == DownloadStatus.Completed) totalBytes ?: downloadedBytes else downloadedBytes

@Composable
internal fun DownloadItem.rowTitle(): String =
    if (!isEpisode) title else episodeTitle?.trim()?.takeIf { it.isNotBlank() }
        ?: episodeNumber?.let { stringResource(Res.string.downloads_desktop_episode_number, it) }
        ?: stringResource(Res.string.streams_episode_fallback_title)

@Composable
internal fun DownloadItem.episodeCode(): String? =
    if (seasonNumber != null && episodeNumber != null) stringResource(Res.string.compose_player_episode_code_full, seasonNumber, episodeNumber) else null

@Composable
internal fun DownloadItem.episodeLine(): String? {
    val code = episodeCode() ?: return null
    return listOfNotNull(code, episodeTitle?.trim()?.takeIf { it.isNotBlank() }).joinToString("  \u00b7  ")
}

@Composable
internal fun episodeCountLabel(count: Int) = downloadCount(Res.string.compose_player_episodes, count)

@Composable
internal fun seasonsLabel(episodes: List<DownloadItem>): String? {
    val seasons = episodes.mapNotNull { it.seasonNumber }.filter { it > 0 }.distinct().sorted()
    return when {
        seasons.isEmpty() -> null
        seasons.size == 1 -> stringResource(Res.string.episodes_season, seasons.first())
        seasons.last() - seasons.first() == seasons.size - 1 ->
            stringResource(Res.string.downloads_desktop_seasons_range, seasons.first(), seasons.last())
        else -> pluralStringResource(Res.plurals.details_season_count, seasons.size, seasons.size)
    }
}

@Composable
internal fun libraryDetail(items: List<DownloadItem>, titles: Int): String =
    listOf(pluralStringResource(Res.plurals.library_desktop_title_count, titles, titles),
        formatDownloadBytes(items.sumOf { it.fileSize })).joinToString("  \u00b7  ")

@Composable
internal fun queueStatusLine(item: DownloadItem, queuePosition: Int?): String {
    val total = item.totalBytes?.takeIf { it > 0L }
    val progress = if (total != null) "${formatDownloadBytes(item.downloadedBytes)} / ${formatDownloadBytes(total)}"
        else formatDownloadBytes(item.downloadedBytes)
    return when (item.status) {
        DownloadStatus.Failed -> item.errorMessage?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.download_failed)
        DownloadStatus.Paused -> stringResource(Res.string.downloads_status_paused, progress)
        DownloadStatus.Completed -> stringResource(Res.string.downloads_status_completed, formatDownloadBytes(item.fileSize))
        DownloadStatus.Downloading -> when {
            item.isQueued -> listOf(stringResource(Res.string.downloads_desktop_queued), queuePositionLabel(queuePosition)).joinToString("  \u00b7  ")
            item.visualState() == DownloadVisualState.Starting -> startingPhaseLabel(item)
            else -> listOfNotNull(
                progress,
                item.bytesPerSecond.takeIf { it > 0 }?.let(::formatDownloadRate),
                downloadTimeLeft(item)?.let { stringResource(Res.string.downloads_desktop_time_left_format, it) },
            ).joinToString("  \u00b7  ")
        }
    }
}

/** Seconds until [item] finishes at its current speed, or null when that can't be told. */
internal fun downloadSecondsLeft(item: DownloadItem): Long? {
    val total = item.totalBytes?.takeIf { it > 0L } ?: return null
    if (item.bytesPerSecond <= 0L) return null
    return (total - item.downloadedBytes).coerceAtLeast(0L) / item.bytesPerSecond
}

@Composable
internal fun formatSecondsLeft(seconds: Long): String = when {
    seconds < 60 -> stringResource(Res.string.downloads_desktop_under_minute)
    seconds < 3600 -> stringResource(Res.string.settings_playback_minutes_value, (seconds / 60).toString())
    else -> {
        val hours = seconds / 3600
        listOf(
            stringResource(if (hours == 1L) Res.string.settings_playback_duration_hour_one else Res.string.settings_playback_duration_hours, hours),
            stringResource(Res.string.settings_playback_minutes_value, ((seconds % 3600) / 60).toString())
        ).joinToString(" ")
    }
}

@Composable
internal fun downloadTimeLeft(item: DownloadItem): String? =
    downloadSecondsLeft(item)?.let { formatSecondsLeft(it) }
