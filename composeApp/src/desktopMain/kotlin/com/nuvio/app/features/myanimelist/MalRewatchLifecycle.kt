package com.nuvio.app.features.myanimelist

import com.nuvio.app.features.details.MetaDetails
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

internal data class MalRewatchAttempt(
    val id: Int,
    val key: String,
    val baseline: Int,
    val attemptId: String,
    val episode: Int,
    val totalEpisodes: Int,
)

internal enum class MalCheckpointResult { CONTINUE, STOP, FINISH }

/** All calls are serialized by the repository's profile authorization mutex. */
internal class MalRewatchLifecycle(
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
    private val client: MalClient,
    private val json: Json,
) {
    suspend fun begin(
        id: Int, key: String, token: String, meta: MetaDetails, season: Int?, episode: Int?,
        isCurrent: () -> Boolean, changed: () -> Unit,
    ): MalRewatchAttempt? {
        val snapshot = client.animeRewatchSnapshot(id, token)
        val current = snapshot.listStatus
        if (!isCurrent()) return null
        if (current?.status != MalStatus.COMPLETED || current.numTimesRewatched >= MAX_MAL_REWATCHES) {
            write(key, null)
            return null
        }
        val previous = load(key)
        // Recover a successful final write whose response was lost before local cleanup.
        // Do not turn the same interrupted session into a new rewatch.
        if (!current.isRewatching && previous != null &&
            previous.attemptId.isNotBlank() && previous.complete(snapshot.totalEpisodes) &&
            current.numTimesRewatched > previous.baseline
        ) {
            write(key, null)
            changed()
            return null
        }
        if (!current.isRewatching) {
            write(key, null)
            val started = client.update(id, token, isRewatching = true)
            if (!isCurrent()) return null
            check(started.isRewatching) { "MyAnimeList did not confirm the rewatch." }
            changed()
        }
        val matched = matchedMalRewatchEpisode(meta, snapshot.totalEpisodes, season, episode) ?: return null
        // Legacy checkpoints tracked position, not verified playback coverage.
        val progress = load(key)?.takeIf { it.baseline == current.numTimesRewatched && it.attemptId.isNotBlank() }
            ?: MalRewatchProgress(baseline = current.numTimesRewatched, attemptId = UUID.randomUUID().toString())
        save(key, progress)
        return MalRewatchAttempt(id, key, progress.baseline, progress.attemptId, matched, snapshot.totalEpisodes)
    }

    fun checkpoint(attempt: MalRewatchAttempt, evidence: MalPlaybackEvidence, threshold: Int): MalCheckpointResult {
        val current = loadAttempt(attempt) ?: return MalCheckpointResult.STOP
        val next = current.checkpoint(attempt.episode, evidence, threshold)
        if (current != next) save(attempt.key, next)
        return when {
            next.complete(attempt.totalEpisodes) -> MalCheckpointResult.FINISH
            attempt.episode in next.completedEpisodes -> MalCheckpointResult.STOP
            else -> MalCheckpointResult.CONTINUE
        }
    }

    suspend fun finish(attempt: MalRewatchAttempt, token: String, isCurrent: () -> Boolean, changed: () -> Unit): Boolean {
        val saved = loadAttempt(attempt) ?: return true
        if (!saved.complete(attempt.totalEpisodes)) return false
        val current = client.listStatus(attempt.id, token)
        if (!isCurrent()) return true
        // A cancelled or externally finished attempt is terminal. Do not start it again on retry.
        if (current?.status != MalStatus.COMPLETED || !current.isRewatching ||
            current.numTimesRewatched != attempt.baseline
        ) {
            write(attempt.key, null)
            changed()
            return true
        }
        val updated = client.update(attempt.id, token, isRewatching = false,
            numTimesRewatched = attempt.baseline + 1)
        if (!isCurrent()) return true
        check(!updated.isRewatching && updated.numTimesRewatched == attempt.baseline + 1) {
            "MyAnimeList did not confirm the completed rewatch."
        }
        write(attempt.key, null)
        changed()
        return true
    }

    private fun loadAttempt(attempt: MalRewatchAttempt): MalRewatchProgress? =
        load(attempt.key)?.takeIf { it.baseline == attempt.baseline && it.attemptId == attempt.attemptId }

    private fun load(key: String): MalRewatchProgress? = read(key)?.let { encoded ->
        runCatching { json.decodeFromString<MalRewatchProgress>(encoded) }.getOrNull()
    }

    private fun save(key: String, progress: MalRewatchProgress) =
        write(key, json.encodeToString(progress))
}
