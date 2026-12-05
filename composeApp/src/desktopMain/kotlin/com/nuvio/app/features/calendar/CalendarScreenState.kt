package com.nuvio.app.features.calendar

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** In-memory, screen-scoped cache: never persisted or shared between profiles. */
internal class CalendarScreenState {
    var snapshot by mutableStateOf(CalendarSnapshot())
        private set
    var isRefreshing by mutableStateOf(false)
        private set
    var refreshRequest by mutableStateOf(0)
        private set
    private var handledRefresh = 0

    fun requestRefresh() { refreshRequest++ }

    suspend fun refresh(targets: List<CalendarTarget>, kids: Boolean, profileId: Int) {
        if (ProfileRepository.activeProfileId != profileId) return
        val now = EpisodeReleaseDatePlatform.nowEpochMs()
        val force = refreshRequest != handledRefresh
        val ids = targets.mapTo(hashSetOf()) { it.id }
        snapshot = snapshot.retain(ids)
        val due = targets.filter { snapshot.isDue(it.id, now, force) }
        isRefreshing = due.isNotEmpty()
        try {
            for (batch in due.chunked(3)) {
                if (ProfileRepository.activeProfileId != profileId) return
                // Subsequent due reads must bypass older detail-screen cache entries.
                val results = refreshCalendarBatch(batch, kids, force || batch.any { it.id in snapshot.series })
                coroutineContext.ensureActive()
                if (ProfileRepository.activeProfileId != profileId) return
                for ((target, result) in results) {
                    snapshot = snapshot.record(target.id, result, EpisodeReleaseDatePlatform.nowEpochMs())
                }
            }
            handledRefresh = refreshRequest
        } finally {
            isRefreshing = false
        }
    }
}
