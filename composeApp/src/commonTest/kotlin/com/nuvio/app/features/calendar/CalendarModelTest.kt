package com.nuvio.app.features.calendar

import com.nuvio.app.core.time.isoEpochDay
import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import com.nuvio.app.core.time.parseEpisodeReleaseLocalDate
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.LibraryUiState
import kotlin.test.*

class CalendarModelTest {
    private val now = requireNotNull(parseEpisodeReleaseEpochMs("2026-12-05T12:00:00Z"))

    @Test
    fun localDateConversionAndPlainDatesUseDifferentSemantics() {
        val show = series("a", "Example", listOf(episode(1, "2026-12-06T00:00:00Z"), episode(2, "2026-12-06")))
        val days = buildCalendarDays(listOf(show), isoEpochDay("2026-12-05"), isoEpochDay("2026-12-06")) {
            parseEpisodeReleaseLocalDate(it) { "2026-12-05" }
        }
        assertEquals(1, days.getValue(isoEpochDay("2026-12-05")).single().episode.episode)
        assertEquals(2, days.getValue(isoEpochDay("2026-12-06")).single().episode.episode)
    }

    @Test
    fun stableIdentityDeduplicatesEpisodesButNotDistinctShowsWithSameName() {
        val release = episode(1, "2026-12-06")
        val shows = listOf(series("a", "Example", listOf(release, release.copy(videoId = "alias"))),
            series("b", "Example", listOf(release)))
        val days = buildCalendarDays(shows, isoEpochDay("2026-12-06"), isoEpochDay("2026-12-06"))
        assertEquals(listOf("a", "b"), days.values.single().map { it.target.id })
    }

    @Test
    fun onlySeriesFromEligibleLibraryListsAreTargets() {
        fun item(id: String, type: String = "series", keys: Set<String> = emptySet()) =
            LibraryItem(id, type, id, listKeys = keys, savedAtEpochMs = now)
        val items = listOf(item("movie", "movie"), item("one"), item("one"), item("two", "anime"),
            item("paused", keys = setOf("simkl:status:hold")),
            item("restricted").copy(genres = listOf("Horror")))
        assertEquals(listOf("one", "two"), calendarTargets(items, kids = true).map { it.id })
        assertEquals(listOf("one", "two", "restricted"), calendarTargets(items, kids = false).map { it.id })
    }

    @Test
    fun invalidAndSpecialEpisodesAreExcluded() {
        assertNull(MetaVideo("special", "Special", released = "2026-12-06", season = 0, episode = 1).toCalendarEpisode())
        assertNull(MetaVideo("unknown", "Unknown", released = "TBD", season = 1, episode = 1).toCalendarEpisode())
        assertNull(MetaVideo("none", "None", season = 1, episode = 1).toCalendarEpisode())
        assertNotNull(MetaVideo("valid", "Valid", released = "2026-12-06", season = 1, episode = 1).toCalendarEpisode())
    }

    @Test
    fun staleAndUnloadedProfileSnapshotsNeverBecomeTargets() {
        val item = LibraryItem("a", "series", "Example", savedAtEpochMs = now)
        val state = LibraryUiState(items = listOf(item), isLoaded = true, profileId = 1)
        assertTrue(scopedCalendarTargets(state, 2, kids = false).isEmpty())
        assertTrue(scopedCalendarTargets(state.copy(isLoaded = false), 1, kids = false).isEmpty())
        assertEquals(listOf("a"), scopedCalendarTargets(state, 1, kids = false).map { it.id })
    }

    @Test
    fun monthGridAlignsToLocaleWeekStartAndContainsLeapDay() {
        val first = isoEpochDay("2028-02-01")
        val monday = calendarMonthGrid(first, 1)
        val sunday = calendarMonthGrid(first, 7)
        assertEquals(isoEpochDay("2028-01-31"), monday.first())
        assertEquals(isoEpochDay("2028-01-30"), sunday.first())
        assertEquals(42, monday.size)
        assertTrue(isoEpochDay("2028-02-29") in monday)
        assertTrue(monday.zipWithNext().all { (a, b) -> b - a == 1L })
    }

    @Test
    fun refreshFailuresPreserveScheduleAndBackOffUntilExplicitRetry() {
        val show = series("a", "Example", listOf(episode(1, "2026-12-06")))
        val snapshot = CalendarSnapshot().record("a", show, now).record("a", null, now)
        assertEquals(show, snapshot.series["a"])
        assertFalse(snapshot.isDue("a", now, false))
        assertTrue(snapshot.isDue("a", now, true))
        assertTrue(snapshot.isDue("a", now + 30 * 60_000L, false))
        assertTrue(snapshot.record("a", show, now).failures.isEmpty())
        assertTrue(snapshot.retain(emptySet()).series.isEmpty())
        assertTrue(snapshot.retain(emptySet()).failures.isEmpty())
    }

    @Test
    fun upcomingScheduleRefreshIsBounded() {
        val future = episode(1, "2027-06-05")
        val soon = episode(2, "2026-12-05T14:00:00Z")
        assertEquals(now + 7 * CALENDAR_DAY_MS, calendarNextRefresh(listOf(future), now))
        assertEquals(now + 5 * 3_600_000L, calendarNextRefresh(listOf(soon), now))
    }

    private fun episode(number: Int, date: String) = CalendarEpisode("episode-$number", 1, number, null, date)

    private fun series(id: String, name: String, episodes: List<CalendarEpisode>) =
        CalendarSeries(CalendarTarget(MetaPreview(id, "series", name)), episodes, now)
}
