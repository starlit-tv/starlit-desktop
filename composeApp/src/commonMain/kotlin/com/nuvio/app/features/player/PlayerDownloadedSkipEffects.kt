package com.nuvio.app.features.player

import androidx.compose.runtime.snapshotFlow
import com.nuvio.app.features.player.skip.AutoSkipSegmentType
import com.nuvio.app.features.player.skip.DownloadedSkipRequest
import com.nuvio.app.features.player.skip.SkipInterval
import com.nuvio.app.features.player.skip.detectDownloadedSkipIntervals
import com.nuvio.app.features.player.skip.resolvePlaybackSkipIntervals
import kotlinx.coroutines.flow.first

/** Runs after provider lookup; the existing chapters and provider markers retain priority. */
internal suspend fun PlayerScreenRuntime.appendDownloadedSkipIntervals(known: List<SkipInterval>) {
    if (privatePlayback || !isSeries) return
    val source = activeSourceUrl?.takeIf { it.startsWith("file:") } ?: return
    val season = activeSeasonNumber ?: return
    val episode = activeEpisodeNumber ?: return
    val playbackKey = activePlaybackKey
    val currentProfile = profileId
    val duration = snapshotFlow {
        if (playbackSnapshotKey == playbackKey && playerControllerSourceUrl == source &&
            !playbackSnapshot.isLoading && playbackSnapshot.durationMs > 0
        ) playbackSnapshot.durationMs else 0L
    }.first { it > 0 }

    val existing = resolvePlaybackSkipIntervals(
        known, playerController?.getPlaybackChapters().orEmpty(), duration, isMovie = false,
    )
    val wanted = setOf(AutoSkipSegmentType.INTRO, AutoSkipSegmentType.OUTRO) -
        existing.mapNotNull { AutoSkipSegmentType.fromSkipIntervalType(it.type) }.toSet()
    if (wanted.isEmpty()) return
    val detected = detectDownloadedSkipIntervals(
        DownloadedSkipRequest(currentProfile, parentMetaId, season, episode, source, duration, wanted),
    )
    if (activePlaybackKey != playbackKey || profileId != currentProfile || privatePlayback ||
        activeSourceUrl != source || !playerSettingsUiState.skipIntroEnabled
    ) return
    providerSkipIntervals = known + detected
}
