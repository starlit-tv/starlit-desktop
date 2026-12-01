package com.nuvio.app.features.player.skip

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

data class SkipInterval(
    val startTime: Double,
    val endTime: Double,
    val type: String,
    val provider: String,
)

data class NextEpisodeInfo(
    val videoId: String,
    val season: Int,
    val episode: Int,
    val title: String,
    val thumbnail: String?,
    val overview: String?,
    val released: String?,
    val hasAired: Boolean,
    val isWatched: Boolean,
    val unairedMessage: String?,
)

enum class NextEpisodeThresholdMode {
    SMART,
    PERCENTAGE,
    MINUTES_BEFORE_END,
}

// --- IntroDb API response models ---

@Serializable
data class IntroDbSegmentsResponse(
    @SerialName("imdb_id") val imdbId: String? = null,
    @SerialName("season") val season: Int? = null,
    @SerialName("episode") val episode: Int? = null,
    @SerialName("intro") val intro: IntroDbSegment? = null,
    @SerialName("recap") val recap: IntroDbSegment? = null,
    @SerialName("outro") val outro: IntroDbSegment? = null,
    @SerialName("post_credits") val postCredits: IntroDbSegment? = null,
    @SerialName("no_intro") val noIntro: Boolean = false,
    @SerialName("no_recap") val noRecap: Boolean = false,
    @SerialName("no_outro") val noOutro: Boolean = false,
)

internal fun IntroDbSegmentsResponse.movieSkipIntervals(): List<SkipInterval> {
    val opening = intro.movieIntervalOrNull("intro")
    val recapSegment = recap.movieIntervalOrNull("recap")
    val credits = outro.movieIntervalOrNull("movie-credits")
    val scene = postCredits.movieIntervalOrNull("post-credits")
    // End-credit skipping must stop before the post-credits scene, even if data overlaps.
    val safeCredits = if (credits != null && scene != null &&
        scene.startTime < credits.endTime && scene.endTime > credits.startTime
    ) {
        credits.copy(endTime = scene.startTime).takeIf { it.endTime > it.startTime }
    } else credits
    return listOfNotNull(opening, recapSegment, safeCredits, scene)
}

private fun IntroDbSegment?.movieIntervalOrNull(type: String): SkipInterval? {
    if (this == null) return null
    val start = startSec ?: startMs?.let { it / 1000.0 } ?: return null
    val end = endSec ?: endMs?.let { it / 1000.0 } ?: return null
    if (!start.isFinite() || !end.isFinite() || start < 0 || end <= start) return null
    return SkipInterval(start, end, type, "introdb")
}

// TheIntroDB's public API also indexes film openings and generic TV episodes.
// A matching release duration alone cannot rule out an unmarked post-credit scene.
@Serializable
internal data class TheIntroDbMediaResponse(
    val intro: List<TheIntroDbSegment>? = null,
    val recap: List<TheIntroDbSegment>? = null,
    val credits: List<TheIntroDbSegment>? = null,
    val preview: List<TheIntroDbSegment>? = null,
    @SerialName("group_duration_ms") val groupDurationMs: Long? = null,
)

@Serializable
internal data class TheIntroDbSegment(
    @SerialName("start_ms") val startMs: Long? = null,
    @SerialName("end_ms") val endMs: Long? = null,
)

internal fun TheIntroDbMediaResponse.skipIntervals(isMovie: Boolean, durationMs: Long = 0): List<SkipInterval> =
    buildList {
        val matchedDuration = groupDurationMs?.takeIf {
            durationMs > 0 && it > 0 && kotlin.math.abs(it - durationMs) <= 2_000L
        }?.let { minOf(it, durationMs) }
        fun addSegments(segments: List<TheIntroDbSegment>?, type: String, allowStartAtZero: Boolean) {
            segments.orEmpty().forEach { segment ->
                val start = segment.startMs ?: if (allowStartAtZero) 0L else return@forEach
                val isCredits = type == "outro" || type == "movie-credits"
                // Open-ended credits need an explicit end boundary even on a matching cut.
                val end = segment.endMs ?: if (isCredits && matchedDuration != null &&
                    start >= durationMs / 2 && durationMs - start <= (if (isMovie) 900_000L else 240_000L)
                ) {
                    preview.orEmpty().mapNotNull { it.startMs }
                        .filter { it > start && it < matchedDuration }
                        .minOrNull() ?: return@forEach
                } else return@forEach
                if (start < 0 || end <= start) return@forEach
                add(SkipInterval(start / 1000.0, end / 1000.0, type, "theintrodb"))
            }
        }
        addSegments(intro, "intro", allowStartAtZero = true)
        addSegments(recap, "recap", allowStartAtZero = true)
        addSegments(credits, if (isMovie) "movie-credits" else "outro", allowStartAtZero = false)
        preview.orEmpty().forEach { segment ->
            val start = segment.startMs ?: return@forEach
            val end = segment.endMs ?: matchedDuration ?: return@forEach
            if (start >= 0 && end > start) {
                add(SkipInterval(start / 1000.0, end / 1000.0, "post-credits", "theintrodb"))
            }
        }
    }.protectPostCredits()

@Serializable
data class IntroDbSegment(
    @SerialName("start_sec") val startSec: Double? = null,
    @SerialName("end_sec") val endSec: Double? = null,
    @SerialName("start_ms") val startMs: Long? = null,
    @SerialName("end_ms") val endMs: Long? = null,
    @SerialName("confidence") val confidence: Double? = null,
    @SerialName("submission_count") val submissionCount: Int? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class SubmitIntroRequest(
    @SerialName("imdb_id") val imdbId: String,
    @SerialName("season") val season: Int,
    @SerialName("episode") val episode: Int,
    @SerialName("start_sec") val startSec: Double,
    @SerialName("end_sec") val endSec: Double,
    @SerialName("start_ms") val startMs: Long,
    @SerialName("end_ms") val endMs: Long,
    @SerialName("segment_type") val segmentType: String,
)

// --- AniSkip API response models ---

@Serializable
data class AniSkipResponse(
    @SerialName("found") val found: Boolean = false,
    @SerialName("results") val results: List<AniSkipResult>? = null,
)

@Serializable
data class AniSkipResult(
    @SerialName("interval") val interval: AniSkipInterval,
    @SerialName("skipType") val skipType: String,
    @SerialName("skipId") val skipId: String? = null,
    @SerialName("episodeLength") val episodeLength: Double? = null,
)

@Serializable
data class AniSkipInterval(
    @SerialName("startTime") val startTime: Double,
    @SerialName("endTime") val endTime: Double,
)

// --- Anime-Skip GraphQL API response models ---

@Serializable
data class AnimeSkipGraphqlResponse(
    @SerialName("data") val data: AnimeSkipData? = null,
    val errors: List<kotlinx.serialization.json.JsonObject>? = null,
)

@Serializable
data class AnimeSkipData(
    @SerialName("findShowsByExternalId") val findShowsByExternalId: List<AnimeSkipShow>? = null,
    @SerialName("findEpisodesByShowId") val findEpisodesByShowId: List<AnimeSkipEpisode>? = null,
)

@Serializable
data class AnimeSkipShow(
    @SerialName("id") val id: String,
)

@Serializable
data class AnimeSkipEpisode(
    @SerialName("season") val season: String? = null,
    @SerialName("number") val number: String? = null,
    @SerialName("timestamps") val timestamps: List<AnimeSkipTimestamp>? = null,
    val baseDuration: Double? = null,
)

internal fun AnimeSkipEpisode.skipIntervals(): List<SkipInterval> {
    val sorted = timestamps.orEmpty().filter { it.at.isFinite() && it.at >= 0 }.sortedBy { it.at }
    return sorted.zipWithNext().mapNotNull { (start, end) ->
        if (end.at <= start.at) return@mapNotNull null
        val type = when (start.type.name.lowercase()) {
            "intro", "new intro" -> "op"
            "mixed intro" -> "mixed-op"
            "credits", "new credits" -> "ed"
            "mixed credits" -> "mixed-ed"
            "recap" -> "recap"
            else -> return@mapNotNull null
        }
        // An isolated Intro marker is not permission to skip the rest of the file.
        SkipInterval(start.at, end.at, type, "animeskip")
    }
}

/** Prefer a complete community submission, never a larger *unsafe* range. */
internal fun List<AnimeSkipEpisode>.bestSkipIntervals(): List<SkipInterval> =
    asSequence()
        .map { it.skipIntervals() }
        .filter { it.isNotEmpty() }
        .maxWithOrNull(
            compareBy<List<SkipInterval>>(
                { intervals ->
                    intervals.map { interval ->
                        when (interval.type) {
                            "op", "mixed-op" -> "opening"
                            "ed", "mixed-ed" -> "ending"
                            else -> interval.type
                        }
                    }.toSet().size
                },
                { it.size },
            ),
        )
        .orEmpty()

@Serializable
data class AnimeSkipTimestamp(
    @SerialName("at") val at: Double,
    @SerialName("type") val type: AnimeSkipTimestampType,
)

@Serializable
data class AnimeSkipTimestampType(
    @SerialName("name") val name: String,
)
