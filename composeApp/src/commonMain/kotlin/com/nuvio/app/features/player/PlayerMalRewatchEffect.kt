package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import com.nuvio.app.features.myanimelist.*
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.player.skip.hasValidSeekTimes
import com.nuvio.app.features.player.skip.internalSkipAction
import com.nuvio.app.features.player.skip.isLocalFingerprint
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import com.nuvio.app.isDesktop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

private data class MalObservation(val key: PlaybackKey, val sample: MalPlaybackSample)

/** One attempt per logical episode, not per source or recomposition. */
@Composable
internal fun PlayerScreenRuntime.BindMalRewatchPlayback() {
    LaunchedEffect(profileId, parentMetaType, parentMetaId, activeVideoId,
        activeSeasonNumber, activeEpisodeNumber, privatePlayback) {
        if (!isDesktop || privatePlayback) return@LaunchedEffect
        val contentId = parentMetaId
        val contentType = parentMetaType
        val playbackProfile = profileId
        val video = activeVideoId
        val season = activeSeasonNumber
        val episode = activeEpisodeNumber
        val tracker = MalPlaybackEvidenceTracker()
        val clock = TimeSource.Monotonic.markNow()
        var lastKey: PlaybackKey? = null
        var latest = tracker.evidence
        var emitted = latest
        var session: MalRewatchPlaybackSession? = null
        var stopped = false
        try {
            snapshotFlow {
                if (profileId != playbackProfile || parentMetaId != contentId || parentMetaType != contentType ||
                    activeVideoId != video || activeSeasonNumber != season || activeEpisodeNumber != episode || privatePlayback
                ) null else malObservation()
            }.mapNotNull { observation ->
                if (observation == null || observation.key != lastKey) tracker.resetAnchor()
                lastKey = observation?.key
                if (observation != null) {
                    latest = tracker.observe(observation.sample, clock.elapsedNow().inWholeMilliseconds)
                }
                val endReached = latest.reachedEnding
                val endPreviouslyEmitted = emitted.reachedEnding
                val checkpointDue = emitted.watchedMs == 0L ||
                    latest.watchedMs - emitted.watchedMs >= MAL_REWATCH_CHECKPOINT_MS ||
                    (endReached && !endPreviouslyEmitted) ||
                    observation?.sample?.playing != true ||
                    latest.durationMs != emitted.durationMs
                if (latest.watchedMs < MAL_REWATCH_START_MS || latest == emitted || !checkpointDue) null
                else latest.also { emitted = it }
            }.conflate().collect { evidence ->
                if (stopped) return@collect
                try {
                    val meta = playerMeta?.takeIf { it.type == contentType && it.id == contentId }
                        ?: return@collect
                    if (!isLikelyMyAnimeListAnime(meta)) { stopped = true; return@collect }
                    // A player transition must not cancel an in-flight MAL write.
                    withContext(NonCancellable) {
                        val active = session ?: openMyAnimeListRewatchPlayback(meta, playbackProfile, season, episode)
                            .also { session = it }
                        stopped = active == null || active.checkpoint(evidence)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Retry at the next checkpoint. Never interrupt playback because tracking is offline.
                }
            }
        } finally {
            // Flush progress when navigating, including a final checkpoint queued during an earlier request.
            if (!stopped && session != null && latest.watchedMs >= MAL_REWATCH_START_MS) {
                withContext(NonCancellable) {
                    try { session?.checkpoint(latest) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* The persisted attempt remains retryable. */ }
                }
            }
        }
    }
}

private fun PlayerScreenRuntime.malObservation(): MalObservation? {
    val meta = playerMeta ?: return null
    if (meta.id != parentMetaId || meta.type != parentMetaType || !isLikelyMyAnimeListAnime(meta)) return null
    val key = activePlaybackKey
    val snapshot = playbackSnapshot
    if (playbackSnapshotKey != key || snapshot.isLoading || !initialResumePositionConfirmed ||
        isScrubbingTimeline || errorMessage != null || isShortPlaceholderDuration(snapshot.durationMs)
    ) return null
    return MalObservation(
        key,
        MalPlaybackSample(snapshot.positionMs, snapshot.durationMs, snapshot.isPlaying,
            snapshot.isEnded, snapshot.playbackSpeed, terminalMalCreditsStart(snapshot.durationMs)),
    )
}

/** Only an explicit terminal credits segment can substitute for the normal ending threshold. */
private fun PlayerScreenRuntime.terminalMalCreditsStart(durationMs: Long): Long? {
    if (durationMs <= 0 || skipIntervals.any { it.type.equals("post-credits", ignoreCase = true) }) return null
    return skipIntervals.asSequence()
        .filter { it.type.trim().lowercase() in PlayerNextEpisodeRules.OUTRO_SEGMENT_TYPES || it.type == "movie-credits" }
        .filter { !it.isLocalFingerprint() && it.hasValidSeekTimes() &&
            it.startTime * 1000.0 >= durationMs * 0.80 &&
            it.endTime * 1000.0 in (durationMs - 5_000L).toDouble()..(durationMs + 1_000L).toDouble() &&
            it.internalSkipAction(skipIntervals, durationMs)?.skipsToPostCredits == false }
        .map { (it.startTime * 1000.0).toLong() }
        .minOrNull()
}
