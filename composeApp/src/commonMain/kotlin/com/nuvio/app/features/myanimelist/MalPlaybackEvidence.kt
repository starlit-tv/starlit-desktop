package com.nuvio.app.features.myanimelist

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal const val MAL_REWATCH_START_MS = 3_000L
internal const val MAL_REWATCH_CHECKPOINT_MS = 20_000L

@Serializable
internal data class MalWatchedRange(val start: Long, val end: Long)

@Serializable
internal data class MalPlaybackEvidence(
    val durationMs: Long,
    val ranges: List<MalWatchedRange> = emptyList(),
    val terminalCreditsStartMs: Long? = null,
) {
    val watchedMs: Long get() = ranges.sumOf { it.end - it.start }

    fun record(start: Long, end: Long): MalPlaybackEvidence {
        if (durationMs <= 0L || start < 0L || end <= start || end > durationMs) return this
        return mergeRanges(listOf(MalWatchedRange(start, end)))
    }

    fun merge(other: MalPlaybackEvidence): MalPlaybackEvidence {
        if (!sameTimeline(durationMs, other.durationMs)) return other
        return copy(
            durationMs = max(durationMs, other.durationMs),
            terminalCreditsStartMs = other.terminalCreditsStartMs ?: terminalCreditsStartMs,
        ).mergeRanges(other.ranges)
    }

    fun qualifiesForCompletion(thresholdPercent: Int): Boolean =
        durationMs > 0L &&
            watchedMs.toDouble() / durationMs >= normalizeMalPlaybackUpdateThresholdPercent(thresholdPercent) / 100.0 &&
            reachedEnding

    val reachedEnding: Boolean get() {
        if (durationMs <= 0L) return false
        val credits = terminalCreditsStartMs?.takeIf { it >= durationMs * 0.80 && it < durationMs }
        val ending = min((durationMs * 0.95).toLong(), credits?.minus(1_000L) ?: durationMs)
        return ranges.any { it.end >= ending }
    }

    private fun mergeRanges(additional: List<MalWatchedRange>): MalPlaybackEvidence {
        val merged = mutableListOf<MalWatchedRange>()
        for (range in (ranges + additional).sortedBy { it.start }) {
            val last = merged.lastOrNull()
            if (last != null && range.start <= last.end) {
                merged[merged.lastIndex] = last.copy(end = max(last.end, range.end))
            } else {
                merged += range
            }
        }
        return copy(ranges = merged)
    }
}

private fun sameTimeline(first: Long, second: Long): Boolean =
    first > 0L && second > 0L && abs(first - second) <= max(1_000L, min(first, second) / 100L)

internal data class MalPlaybackSample(
    val positionMs: Long,
    val durationMs: Long,
    val playing: Boolean,
    val ended: Boolean = false,
    val speed: Float = 1f,
    val terminalCreditsStartMs: Long? = null,
)

/** Count unique media intervals observed during real playback, not playhead jumps or repeated segments. */
internal class MalPlaybackEvidenceTracker {
    private var previous: MalPlaybackSample? = null
    private var previousAtMs = 0L
    var evidence = MalPlaybackEvidence(0L)
        private set

    fun resetAnchor() { previous = null }

    fun observe(sample: MalPlaybackSample, elapsedMs: Long): MalPlaybackEvidence {
        if (sample.durationMs <= 0L || sample.positionMs !in 0L..sample.durationMs) {
            resetAnchor()
            return evidence
        }
        if (!sameTimeline(evidence.durationMs, sample.durationMs)) {
            evidence = MalPlaybackEvidence(sample.durationMs)
            resetAnchor()
        }
        val last = previous
        val elapsed = elapsedMs - previousAtMs
        val delta = sample.positionMs - (last?.positionMs ?: sample.positionMs)
        // Reject discontinuities, stalls and seek jumps. The tolerance only covers polling jitter.
        val speed = max(last?.speed ?: 1f, sample.speed).coerceIn(0.1f, 4f)
        if (last?.playing == true && (sample.playing || sample.ended) &&
            elapsed in 1L..5_000L && delta > 0L && delta <= elapsed * speed + 600L
        ) {
            val duration = max(evidence.durationMs, sample.durationMs)
            evidence = evidence.copy(
                durationMs = duration,
                terminalCreditsStartMs = sample.terminalCreditsStartMs ?: evidence.terminalCreditsStartMs,
            ).record(last.positionMs, sample.positionMs)
        }
        previous = sample.takeIf { it.playing }
        previousAtMs = elapsedMs
        return evidence
    }
}

/** A playback-bound attempt; completion must never open a new rewatch when retried. */
internal fun interface MalRewatchPlaybackSession {
    /** True when no more checkpoints are needed for this episode. */
    suspend fun checkpoint(evidence: MalPlaybackEvidence): Boolean
}
