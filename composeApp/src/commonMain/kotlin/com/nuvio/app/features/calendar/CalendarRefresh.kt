package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.notifications.normalizeSeriesType
import com.nuvio.app.features.profiles.KidsContentPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

internal data class CalendarRetry(val failures: Int, val nextRetryAt: Long)

internal data class CalendarSnapshot(
    val series: Map<String, CalendarSeries> = emptyMap(),
    val failures: Map<String, CalendarRetry> = emptyMap(),
) {
    fun retain(ids: Set<String>) = copy(
        series = series.filterKeys { it in ids },
        failures = failures.filterKeys { it in ids },
    )

    fun isDue(id: String, now: Long, force: Boolean): Boolean =
        force || (failures[id]?.nextRetryAt ?: 0L) <= now && (series[id]?.nextRefreshAt ?: 0L) <= now

    fun record(id: String, result: CalendarSeries?, now: Long): CalendarSnapshot {
        if (result != null) return copy(series = series + (id to result), failures = failures - id)
        val count = (failures[id]?.failures ?: 0) + 1
        val retry = now + minOf(CALENDAR_DAY_MS, 1_800_000L shl (count - 1).coerceIn(0, 6))
        return copy(failures = failures + (id to CalendarRetry(count, retry)))
    }
}

internal fun trimCalendarEpisodes(episodes: List<CalendarEpisode>, now: Long): List<CalendarEpisode> {
    val dated = episodes.mapNotNull { episode ->
        parseEpisodeReleaseEpochMs(episode.released)?.let { it to episode }
    }.filter { it.first >= now - 63 * CALENDAR_DAY_MS }
        .sortedBy { it.first }
        .distinctBy { it.second.season to it.second.episode }
    val upcoming = dated.filter { it.first >= now }.take(60)
    val recent = dated.filter { it.first < now }.takeLast((60 - minOf(upcoming.size, 30)).coerceAtLeast(0))
    return (recent + upcoming.take(60 - recent.size)).map { it.second }
}

internal fun calendarNextRefresh(episodes: List<CalendarEpisode>, now: Long, hasOlderEpisodes: Boolean = false): Long {
    val dates = episodes.mapNotNull { parseEpisodeReleaseEpochMs(it.released) }
    val upcoming = dates.filter { it > now }.minOrNull()
    val latest = dates.filter { it <= now }.maxOrNull()
    return when {
        upcoming != null -> minOf(upcoming + 3 * 3_600_000L, now + 7 * CALENDAR_DAY_MS)
        latest != null && latest >= now - 14 * CALENDAR_DAY_MS -> now + 2 * CALENDAR_DAY_MS
        latest != null -> now + 7 * CALENDAR_DAY_MS
        hasOlderEpisodes -> now + 30 * CALENDAR_DAY_MS
        else -> now + 14 * CALENDAR_DAY_MS
    }
}

/** Process at most three metadata requests concurrently; cancellation never becomes a failure. */
internal suspend fun refreshCalendarBatch(
    targets: List<CalendarTarget>,
    kids: Boolean,
    force: Boolean,
): List<Pair<CalendarTarget, CalendarSeries?>> = coroutineScope {
    targets.map { target -> async {
        target to withTimeoutOrNull(25_000L) { fetchCalendarSeries(target, kids, force) }
    } }.awaitAll()
}

private suspend fun fetchCalendarSeries(target: CalendarTarget, kids: Boolean, force: Boolean): CalendarSeries? {
    val meta = try {
        MetaDetailsRepository.fetch(normalizeSeriesType(target.type), target.id, cacheResult = false, forceRefresh = force)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } ?: return null
    val now = EpisodeReleaseDatePlatform.nowEpochMs()
    val candidates = if (kids && KidsContentPolicy.isRestricted(meta)) emptyList()
        else meta.videos.mapNotNull { it.toCalendarEpisode() }
    val episodes = trimCalendarEpisodes(candidates, now)
    return CalendarSeries(target, episodes, calendarNextRefresh(episodes, now, candidates.isNotEmpty()))
}
