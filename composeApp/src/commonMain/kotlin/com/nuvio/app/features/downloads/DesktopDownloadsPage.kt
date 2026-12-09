package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Which downloads the desktop page lists. */
internal enum class DownloadsFilter(val label: StringResource) {
    All(Res.string.library_filter_all),
    Active(Res.string.downloads_desktop_downloading),
    Ready(Res.string.downloads_desktop_ready_to_watch),
    Paused(Res.string.downloads_mobile_paused),
    Failed(Res.string.downloads_status_failed);

    fun matches(item: DownloadItem): Boolean = when (this) {
        All -> true
        Active -> item.status == DownloadStatus.Downloading
        Ready -> item.status == DownloadStatus.Completed
        Paused -> item.status == DownloadStatus.Paused
        Failed -> item.status == DownloadStatus.Failed
    }
}

/**
 * The desktop layout of Downloads: an overview of speed and space, a filterable transfer queue with
 * live swarm figures, a card grid of everything ready to watch, and a page per series.
 * Mobile keeps the list in DownloadsScreen.
 */
internal fun LazyListScope.desktopDownloadsContent(
    uiState: DownloadsUiState,
    selectedShowId: String?,
    filter: DownloadsFilter,
    onFilterChange: (DownloadsFilter) -> Unit,
    canManage: Boolean,
    visibleIds: Set<String>,
    selection: Set<String>,
    storageStrip: (@Composable () -> Unit)?,
    onOpenSettings: () -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onRemoveSelected: () -> Unit,
    onToggleSelection: (Set<String>) -> Unit,
    onOpenDownload: (DownloadItem) -> Unit,
    onOpenShow: (showId: String, title: String) -> Unit,
    onOpenDetails: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val selecting = selection.isNotEmpty()
    if (selectedShowId == null) {
        item(key = "overview") { PageWidth { DownloadsOverview(uiState) } }
        if (storageStrip != null) item(key = "storage") { PageWidth { storageStrip() } }
        item(key = "toolbar") { PageWidth { DownloadsToolbar(uiState, filter, onFilterChange, onOpenSettings) } }
    } else {
        val episodes = uiState.completedItems.filter { it.isEpisode && it.parentMetaId == selectedShowId }.sortedForSeriesDownloads()
        item(key = "show-banner") { PageWidth { ShowBanner(episodes, onPlay = onOpenDownload) } }
    }
    if (canManage && visibleIds.isNotEmpty()) {
        item(key = "selection") {
            PageWidth {
                SelectionBar(
                    allSelected = selection.containsAll(visibleIds),
                    selectedCount = selection.size,
                    onSelectAll = onSelectAll,
                    onClear = onClearSelection,
                    onRemove = onRemoveSelected,
                )
            }
        }
    }
    if (selectedShowId == null) {
        rootSections(uiState, filter, selection, selecting, onToggleSelection, onOpenDownload, onOpenShow, onOpenDetails, onDelete)
    } else {
        showSections(uiState, selectedShowId, selection, onToggleSelection, onOpenDownload, onDelete)
    }
}

private fun LazyListScope.rootSections(
    uiState: DownloadsUiState,
    filter: DownloadsFilter,
    selection: Set<String>,
    selecting: Boolean,
    onToggleSelection: (Set<String>) -> Unit,
    onOpenDownload: (DownloadItem) -> Unit,
    onOpenShow: (showId: String, title: String) -> Unit,
    onOpenDetails: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val active = uiState.activeItems
    val shown = active.filter(filter::matches)
    val queued = active.filter { it.isQueued }.map { it.id }
    if (shown.isNotEmpty()) {
        item(key = "queue-header") {
            PageWidth {
                DownloadsSectionHeader(
                    title = if (filter == DownloadsFilter.All) stringResource(Res.string.downloads_desktop_queue) else stringResource(filter.label),
                    detail = queueSummary(active),
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(Res.string.downloads_desktop_at_once), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.nuvio.colors.textMuted)
                            ParallelDownloadsControl(compact = true)
                        }
                    },
                )
            }
        }
        items(shown, key = { it.id }) { item ->
            PageWidth {
                QueueCard(
                    item = item,
                    queuePosition = queued.indexOf(item.id).takeIf { it >= 0 }?.plus(1),
                    sharedWith = active.count { it.id != item.id && it.torrentHash != null && it.torrentHash == item.torrentHash &&
                        it.status == DownloadStatus.Downloading && !it.isQueued },
                    selected = item.id in selection,
                    onToggle = { onToggleSelection(setOf(item.id)) },
                    onOpenDetails = { onOpenDetails(item.id) },
                    onDelete = { onDelete(item.id) },
                )
            }
        }
    }

    val showLibrary = filter == DownloadsFilter.All || filter == DownloadsFilter.Ready
    val shows = if (!showLibrary) emptyList() else uiState.completedItems.filter(DownloadItem::isEpisode).groupBy { it.parentMetaId }
        .values.map { it.sortedForSeriesDownloads() }.sortedBy { it.first().title.lowercase() }
    val movies = if (!showLibrary) emptyList() else uiState.completedItems.filterNot(DownloadItem::isEpisode).sortedBy { it.title.lowercase() }
    if (shows.isNotEmpty()) {
        item(key = "shows-header") {
            PageWidth { DownloadsSectionHeader(stringResource(Res.string.downloads_section_shows), libraryDetail(shows.flatten(), titles = shows.size)) }
        }
        item(key = "shows-grid") {
            PageWidth {
                LibraryGrid(shows) { episodes, modifier ->
                    val first = episodes.first()
                    val ids = episodes.map { it.id }.toSet()
                    LibraryCard(
                        modifier = modifier,
                        title = first.title,
                        detail = "${episodeCountLabel(episodes.size)}  ·  ${formatDownloadBytes(episodes.sumOf { it.fileSize })}",
                        secondary = seasonsLabel(episodes),
                        art = first.poster ?: first.background ?: first.episodeThumbnail,
                        selection = when {
                            selection.containsAll(ids) -> ToggleableState.On
                            ids.any { it in selection } -> ToggleableState.Indeterminate
                            else -> ToggleableState.Off
                        },
                        selectionLabel = stringResource(Res.string.downloads_select_item, first.title),
                        selecting = selecting,
                        onClick = { onOpenShow(first.parentMetaId, first.title) },
                        onToggle = { onToggleSelection(ids) },
                        primaryLabel = episodes.firstOrNull { it.canRequestPlayback }?.let { next ->
                            next.episodeCode()?.let { stringResource(Res.string.action_play_episode, it) } ?: stringResource(Res.string.action_play)
                        },
                        onPrimary = { episodes.firstOrNull { it.canRequestPlayback }?.let(onOpenDownload) },
                        secondaryLabel = stringResource(Res.string.compose_player_episodes),
                        onSecondary = { onOpenShow(first.parentMetaId, first.title) },
                    )
                }
            }
        }
    }
    if (movies.isNotEmpty()) {
        item(key = "movies-header") {
            PageWidth { DownloadsSectionHeader(stringResource(Res.string.downloads_section_movies), libraryDetail(movies, titles = movies.size)) }
        }
        item(key = "movies-grid") {
            PageWidth {
                LibraryGrid(movies) { movie, modifier ->
                    LibraryCard(
                        modifier = modifier,
                        title = movie.title,
                        detail = formatDownloadBytes(movie.fileSize),
                        secondary = movie.streamTitle.takeIf { it.isNotBlank() },
                        art = movie.poster ?: movie.background,
                        selection = if (movie.id in selection) ToggleableState.On else ToggleableState.Off,
                        selectionLabel = stringResource(Res.string.downloads_select_item, movie.title),
                        selecting = selecting,
                        onClick = { if (movie.canRequestPlayback) onOpenDownload(movie) },
                        onToggle = { onToggleSelection(setOf(movie.id)) },
                        primaryLabel = stringResource(Res.string.action_play).takeIf { movie.canRequestPlayback },
                        onPrimary = { onOpenDownload(movie) },
                        onDelete = { onDelete(movie.id) },
                    )
                }
            }
        }
    }
    if (uiState.items.isEmpty()) {
        item(key = "empty") {
            PageWidth {
                EmptyState(
                    title = stringResource(Res.string.downloads_empty_title),
                    message = stringResource(Res.string.downloads_mobile_empty_description),
                )
            }
        }
    } else if (shown.isEmpty() && shows.isEmpty() && movies.isEmpty()) {
        item(key = "empty-filter") {
            PageWidth { EmptyState(title = stringResource(Res.string.downloads_desktop_empty_filter), message = null) }
        }
    }
}

private fun LazyListScope.showSections(
    uiState: DownloadsUiState,
    showId: String,
    selection: Set<String>,
    onToggleSelection: (Set<String>) -> Unit,
    onOpenDownload: (DownloadItem) -> Unit,
    onDelete: (String) -> Unit,
) {
    val seasons = uiState.completedItems.filter { it.isEpisode && it.parentMetaId == showId }
        .sortedForSeriesDownloads()
        .groupBy { it.seasonNumber ?: 0 }
        .toList()
        .sortedBy { (season, _) -> if (season == 0) Int.MAX_VALUE else season }
    if (seasons.isEmpty()) {
        item(key = "empty") { PageWidth { EmptyState(stringResource(Res.string.downloads_empty_episodes), message = null) } }
        return
    }
    seasons.forEach { (season, episodes) ->
        item(key = "season-$season") {
            PageWidth {
                DownloadsSectionHeader(
                    title = if (season == 0) stringResource(Res.string.episodes_specials) else stringResource(Res.string.episodes_season, season),
                    detail = "${episodeCountLabel(episodes.size)}  ·  ${formatDownloadBytes(episodes.sumOf { it.fileSize })}",
                )
            }
        }
        items(episodes, key = { it.id }) { episode ->
            PageWidth {
                EpisodeRow(
                    item = episode,
                    selected = episode.id in selection,
                    onToggle = { onToggleSelection(setOf(episode.id)) },
                    onPlay = { onOpenDownload(episode) },
                    onDelete = { onDelete(episode.id) },
                )
            }
        }
    }
}
