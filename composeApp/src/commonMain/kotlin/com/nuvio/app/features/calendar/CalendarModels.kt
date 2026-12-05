package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.isoEpochDay
import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.core.time.parseEpisodeReleaseLocalDate
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.LibraryUiState
import com.nuvio.app.features.library.toMetaPreview
import com.nuvio.app.features.notifications.isSeriesLibraryType
import com.nuvio.app.features.profiles.KidsContentPolicy
import com.nuvio.app.features.simkl.SimklListStatus
import com.nuvio.app.features.simkl.simklLibraryStatusDefinitions

// Calendar concepts adapted from NuvioMobile #2889 (GPL-3.0).
internal const val CALENDAR_DAY_MS = 86_400_000L
internal const val CALENDAR_AGENDA_PAST_DAYS = 7L
internal const val CALENDAR_FUTURE_DAYS = 120L
internal const val CALENDAR_MAX_TARGETS = 150

internal data class CalendarTarget(val preview: MetaPreview) {
    val id: String get() = preview.id
    val type: String get() = preview.type
}

internal data class CalendarEpisode(
    val videoId: String,
    val season: Int,
    val episode: Int,
    val title: String?,
    val released: String,
)

internal data class CalendarSeries(
    val target: CalendarTarget,
    val episodes: List<CalendarEpisode>,
    val nextRefreshAt: Long,
)

internal data class CalendarEntry(
    val target: CalendarTarget,
    val episode: CalendarEpisode,
    val day: Long,
    val releasedAt: Long,
) {
    val key get() = "${target.type}:${target.id}:${episode.season}:${episode.episode}"
}

private val pausedListKeys = simklLibraryStatusDefinitions
    .filter { it.status == SimklListStatus.ON_HOLD || it.status == SimklListStatus.DROPPED }
    .mapTo(hashSetOf()) { it.key }

internal fun calendarTargets(items: List<LibraryItem>, kids: Boolean): List<CalendarTarget> =
    items.asSequence()
        .filter { (isSeriesLibraryType(it.type) || it.type.equals("anime", ignoreCase = true)) && it.id.isNotBlank() }
        .filterNot { item -> item.listKeys.any { it in pausedListKeys } }
        .sortedByDescending { it.savedAtEpochMs }
        .map { it.toMetaPreview() }
        .filterNot { kids && KidsContentPolicy.isRestricted(it) }
        .distinctBy { it.id }
        .take(CALENDAR_MAX_TARGETS)
        .map(::CalendarTarget)
        .toList()

internal fun scopedCalendarTargets(library: LibraryUiState, profileId: Int, kids: Boolean): List<CalendarTarget> =
    if (library.profileId == profileId && library.isLoaded) calendarTargets(library.items, kids) else emptyList()

internal fun MetaVideo.toCalendarEpisode(): CalendarEpisode? {
    val season = season?.takeIf { it > 0 } ?: return null
    val episode = episode?.takeIf { it > 0 } ?: return null
    val released = released?.takeIf { parseEpisodeReleaseEpochMs(it) != null } ?: return null
    if (id.isBlank()) return null
    return CalendarEpisode(id, season, episode, title.takeIf { it.isNotBlank() }, released)
}

internal fun buildCalendarDays(
    series: List<CalendarSeries>,
    from: Long,
    through: Long,
    localDay: (String) -> String? = { parseEpisodeReleaseLocalDate(it) },
): Map<Long, List<CalendarEntry>> = series.asSequence()
    .flatMap { show ->
        show.episodes.asSequence().mapNotNull { episode ->
            val day = localDay(episode.released)?.let(::isoEpochDay) ?: return@mapNotNull null
            val instant = parseEpisodeReleaseEpochMs(episode.released) ?: return@mapNotNull null
            if (day !in from..through) null else CalendarEntry(show.target, episode, day, instant)
        }
    }
    .sortedWith(compareBy<CalendarEntry> { it.day }.thenBy { it.releasedAt }
        .thenBy { it.target.preview.name.lowercase() }.thenBy { it.episode.season }.thenBy { it.episode.episode })
    .distinctBy { it.key }
    .groupBy { it.day }

internal fun calendarMonthGrid(firstDay: Long, firstWeekday: Int): List<Long> {
    val weekday = (firstDay + 3L).mod(7L).toInt() + 1
    val offset = (weekday - firstWeekday).mod(7)
    return List(42) { firstDay - offset + it }
}
