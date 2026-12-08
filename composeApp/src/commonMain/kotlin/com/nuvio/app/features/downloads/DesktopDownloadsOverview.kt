package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.tabular
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** Speed, what is ready to watch and the space it takes, in one row of tiles. */
@Composable
internal fun DownloadsOverview(uiState: DownloadsUiState) {
    val tokens = MaterialTheme.nuvio
    val running = uiState.items.filter { it.status == DownloadStatus.Downloading && !it.isQueued }
    val waiting = uiState.items.count { it.isQueued }
    val totalSpeed = running.sumOf { it.bytesPerSecond }
    // Sampled whenever the combined speed changes, so the line shows the recent trend without a timer.
    val history = remember { mutableStateListOf<Long>() }
    val speed by rememberUpdatedState(totalSpeed)
    LaunchedEffect(Unit) {
        snapshotFlow { speed }.collect { value ->
            history.add(value)
            while (history.size > SpeedHistoryLength) history.removeAt(0)
        }
    }
    val ready = uiState.completedItems
    val readyEpisodes = ready.count { it.isEpisode }
    val readyMovies = ready.size - readyEpisodes
    val shows = ready.filter { it.isEpisode }.map { it.parentMetaId }.distinct().size
    val onDisk = uiState.items.sumOf { it.fileSize }
    val tiles: List<@Composable (Modifier) -> Unit> = listOf(
        { modifier ->
            DownloadsStatTile(
                label = stringResource(Res.string.downloads_desktop_download_speed),
                value = if (running.isEmpty()) stringResource(Res.string.downloads_desktop_idle) else formatDownloadRate(totalSpeed),
                caption = when {
                    running.isEmpty() && waiting == 0 -> stringResource(Res.string.downloads_desktop_nothing_transferring)
                    else -> listOfNotNull(
                        running.size.takeIf { it > 0 }?.let { stringResource(Res.string.remote_pc_tab_downloads_active, it) },
                        waiting.takeIf { it > 0 }?.let { downloadCount(Res.string.downloads_desktop_queued, it) },
                        running.mapNotNull { downloadSecondsLeft(it) }.maxOrNull()?.let { stringResource(Res.string.downloads_desktop_time_left_format, formatSecondsLeft(it)) },
                    ).joinToString("  ·  ")
                },
                icon = Icons.Rounded.Speed,
                modifier = modifier,
                footer = {
                    SpeedChart(
                        series = listOf(history.toList() to tokens.colors.accent),
                        capacity = SpeedHistoryLength,
                        modifier = Modifier.fillMaxWidth().height(30.dp),
                    )
                },
            )
        },
        { modifier ->
            DownloadsStatTile(
                label = stringResource(Res.string.downloads_desktop_ready_to_watch),
                value = when {
                    ready.isEmpty() -> stringResource(Res.string.compose_player_none)
                    readyMovies == 0 -> episodeCountLabel(readyEpisodes)
                    readyEpisodes == 0 -> downloadCount(Res.string.downloads_section_movies, readyMovies)
                    else -> pluralStringResource(Res.plurals.library_desktop_title_count, ready.size, ready.size)
                },
                caption = when {
                    ready.isEmpty() -> stringResource(Res.string.downloads_desktop_offline_hint)
                    readyMovies == 0 -> downloadCount(Res.string.downloads_section_shows, shows)
                    readyEpisodes == 0 -> stringResource(Res.string.downloads_desktop_offline_hint)
                    else -> listOf(episodeCountLabel(readyEpisodes), downloadCount(Res.string.downloads_section_movies, readyMovies)).joinToString("  \u00b7  ")
                },
                icon = Icons.Rounded.CheckCircle,
                modifier = modifier,
            )
        },
        { modifier ->
            DownloadsStatTile(
                label = stringResource(Res.string.downloads_desktop_on_disk),
                value = formatDownloadBytes(onDisk),
                caption = DownloadDesktopFeatures.directory()?.let { stringResource(Res.string.downloads_desktop_saving_to, it) },
                icon = Icons.Rounded.Storage,
                modifier = modifier,
            )
        },
    )
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        if (maxWidth >= 720.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                tiles.forEach { tile -> tile(Modifier.weight(1f).height(168.dp)) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                tiles.forEach { tile -> tile(Modifier.fillMaxWidth()) }
            }
        }
    }
}

private const val SpeedHistoryLength = 48

/** Filters on the left; queue-wide actions and settings on the right. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadsToolbar(
    uiState: DownloadsUiState,
    filter: DownloadsFilter,
    onFilterChange: (DownloadsFilter) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val counts = DownloadsFilter.entries.associateWith { f -> uiState.items.count(f::matches) }
    val filters: @Composable () -> Unit = {
        DownloadsFilter.entries
            // Paused and Failed only appear when something is in them, or while one is chosen.
            .filter { it == filter || it == DownloadsFilter.All || it == DownloadsFilter.Active || it == DownloadsFilter.Ready || (counts[it] ?: 0) > 0 }
            .forEach { option ->
                FilterChip(
                    label = stringResource(option.label),
                    count = (counts[option] ?: 0).takeIf { option != DownloadsFilter.All },
                    selected = option == filter,
                    onClick = { onFilterChange(option) },
                )
            }
    }
    val running = uiState.items.count { it.status == DownloadStatus.Downloading }
    val paused = uiState.items.count { it.status == DownloadStatus.Paused }
    val actions: @Composable () -> Unit = {
        DownloadsPillButton(stringResource(Res.string.downloads_mobile_pause_all), Icons.Rounded.Pause,
            DownloadsRepository::pauseActiveDownloads, enabled = running > 0)
        DownloadsPillButton(stringResource(Res.string.downloads_mobile_resume_all), Icons.Rounded.PlayArrow,
            DownloadsRepository::resumeAll, enabled = paused > 0)
        DownloadsPillButton(stringResource(Res.string.downloads_desktop_settings), Icons.Rounded.Tune, onOpenSettings)
    }
    // A Column, so the divider sits under the toolbar instead of over it.
    Column(Modifier.fillMaxWidth()) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        // Below this the chips and the actions each get their own row instead of wrapping into each other.
        if (maxWidth >= 1120.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    filters()
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { filters() }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(top = 14.dp).height(1.dp).background(tokens.colors.borderSubtle))
    }
}

@Composable
private fun FilterChip(label: String, count: Int?, selected: Boolean, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) tokens.colors.textPrimary else Color.Transparent)
            .border(1.dp, if (selected) Color.Transparent else tokens.colors.borderSubtle, CircleShape)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val content = if (selected) tokens.colors.background else tokens.colors.textSecondary
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = content, maxLines = 1)
        count?.let {
            Text(
                "$it",
                modifier = Modifier.clip(CircleShape).background(content.copy(alpha = 0.14f)).padding(horizontal = 7.dp, vertical = 1.dp),
                style = MaterialTheme.typography.labelSmall.tabular,
                color = content,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SelectionBar(allSelected: Boolean, selectedCount: Int, onSelectAll: () -> Unit, onClear: () -> Unit, onRemove: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    val count: @Composable () -> Unit = {
        if (selectedCount > 0) {
            Text(
                text = stringResource(Res.string.downloads_mobile_selected_count, selectedCount),
                modifier = Modifier.padding(start = 10.dp, end = 6.dp),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
    val selectAll: @Composable () -> Unit = {
        TextButton(onClick = onSelectAll, enabled = !allSelected) { Text(stringResource(Res.string.downloads_select_all)) }
    }
    val clear: @Composable () -> Unit = {
        TextButton(onClick = onClear, enabled = selectedCount > 0) { Text(stringResource(Res.string.downloads_clear_selection)) }
    }
    val remove: @Composable () -> Unit = {
        TextButton(
            onClick = onRemove,
            enabled = selectedCount > 0,
            colors = ButtonDefaults.textButtonColors(contentColor = tokens.colors.danger),
        ) {
            Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(Res.string.downloads_remove_selected, selectedCount))
        }
    }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selectedCount > 0) tokens.colors.accent.copy(alpha = 0.12f) else Color.Transparent)
            .padding(horizontal = 4.dp),
    ) {
        if (maxWidth < 600.dp) {
            FlowRow(itemVerticalAlignment = Alignment.CenterVertically) { count(); selectAll(); clear(); remove() }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                count(); selectAll(); clear()
                Spacer(Modifier.weight(1f))
                remove()
            }
        }
    }
}
