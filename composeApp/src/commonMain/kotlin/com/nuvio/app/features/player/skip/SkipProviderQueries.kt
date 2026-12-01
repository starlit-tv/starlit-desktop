package com.nuvio.app.features.player.skip

import kotlinx.coroutines.CancellationException
import kotlin.math.abs

internal enum class SkipLookupStatus { DATA, NO_DATA, CONFIRMED_ABSENT, FAILED }

internal data class SkipProviderData(
    val intervals: List<SkipInterval> = emptyList(),
    val confirmedAbsent: Set<String> = emptySet(),
    val status: SkipLookupStatus = SkipLookupStatus.NO_DATA,
) {
    val complete: Boolean
        get() = setOf("intro", "outro").all { category ->
            category in confirmedAbsent || (category == "outro" && "movie-credits" in confirmedAbsent) ||
                intervals.any { skipCategory(it) == category || (category == "outro" && it.type == "movie-credits") }
        }
}

internal fun IntroDbSegmentsResponse.toProviderData(isMovie: Boolean): SkipProviderData {
    val absent = buildSet {
        if (noIntro) add("intro")
        if (noRecap) add("recap")
        if (noOutro) add(if (isMovie) "movie-credits" else "outro")
    }
    val intervals = if (isMovie) movieSkipIntervals() else listOfNotNull(
        intro.toInterval("intro"), recap.toInterval("recap"), outro.toInterval("outro"),
        postCredits.toInterval("post-credits"),
    )
    return providerData(intervals.filter { skipCategory(it) !in absent }, absent)
}

private fun IntroDbSegment?.toInterval(type: String): SkipInterval? {
    if (this == null) return null
    val start = startSec ?: startMs?.let { it / 1000.0 } ?: return null
    val end = endSec ?: endMs?.let { it / 1000.0 } ?: return null
    return SkipInterval(start, end, type, "introdb").takeIf { it.hasValidSeekTimes() }
}

internal fun providerData(intervals: List<SkipInterval>, absent: Set<String> = emptySet()): SkipProviderData {
    val valid = intervals.filter { it.hasValidSeekTimes() }
    val status = when {
        valid.isNotEmpty() -> SkipLookupStatus.DATA
        absent.isNotEmpty() -> SkipLookupStatus.CONFIRMED_ABSENT
        else -> SkipLookupStatus.NO_DATA
    }
    return SkipProviderData(valid, absent, status)
}

internal inline fun <T> SkipApiResult<T>.toProviderData(transform: (T) -> SkipProviderData): SkipProviderData =
    when (this) {
        is SkipApiResult.Data -> transform(value)
        SkipApiResult.Missing -> SkipProviderData()
        is SkipApiResult.Failed -> SkipProviderData(status = SkipLookupStatus.FAILED)
    }

internal fun AniSkipResponse.intervalsForDuration(durationMs: Long): List<SkipInterval> {
    if (!found) return emptyList()
    return results.orEmpty().filter {
        val sourceLength = it.episodeLength
        durationMs <= 0 || sourceLength == null || sourceLength <= 0 ||
            abs(sourceLength - durationMs / 1000.0) <= 10.0
    }.map {
        SkipInterval(it.interval.startTime, it.interval.endTime, it.skipType, "aniskip")
    }.filter { it.hasValidSeekTimes() && (durationMs <= 0 || it.endTime <= durationMs / 1000.0) }
}

internal fun matchingAnimeSkipEpisodes(
    episodes: List<AnimeSkipEpisode>, episode: Int, durationMs: Long,
): List<AnimeSkipEpisode> {
    val matches = episodes.filter { it.number?.toDoubleOrNull() == episode.toDouble() }
    // An AniList entry can map to a show covering several seasons. Do not select
    // a duplicate episode number from an unrelated season without an exact mapping.
    if (matches.mapNotNull { it.season?.takeIf(String::isNotBlank) }.distinct().size > 1) return emptyList()
    if (durationMs <= 0) return matches
    val exact = matches.filter {
        val duration = it.baseDuration
        duration != null && duration > 0 && abs(duration - durationMs / 1000.0) <= 10.0
    }
    return exact.ifEmpty { matches.filter { it.baseDuration == null || it.baseDuration <= 0 } }
}

internal object SkipProviderQueries {
    private val cache = SkipLookupCache<String, SkipProviderData>()
    private val showIds = SkipLookupCache<String, List<String>>()

    suspend fun introDb(imdb: String, season: Int?, episode: Int?): SkipProviderData =
        cached("introdb:$imdb:$season:$episode") {
            val result = if (season == null || episode == null) SkipIntroApi.getIntroDbMovieSegments(imdb)
            else SkipIntroApi.getIntroDbSegments(imdb, season, episode)
            result.toProviderData { it.toProviderData(season == null || episode == null) }
        }

    suspend fun theIntroDb(imdb: String, season: Int?, episode: Int?, durationMs: Long): SkipProviderData =
        cached("theintrodb:$imdb:$season:$episode:$durationMs") {
            val movie = season == null || episode == null
            SkipIntroApi.getTheIntroDbSegments(imdb, season, episode, durationMs).toProviderData {
                providerData(it.skipIntervals(movie, durationMs))
            }
        }

    suspend fun aniSkip(mal: String, episode: Int, durationMs: Long): SkipProviderData =
        cached("aniskip:$mal:$episode:$durationMs") {
            val exact = SkipIntroApi.getAniSkipTimes(mal, episode, durationMs).toProviderData {
                providerData(it.intervalsForDuration(durationMs))
            }
            if (durationMs <= 0 || exact.status == SkipLookupStatus.FAILED || exact.complete) return@cached exact
            // Some submissions lack a duration and are not returned by the filtered query.
            // Retain explicit, compatible bounds, never blindly rescale another cut.
            val fallback = SkipIntroApi.getAniSkipTimes(mal, episode).toProviderData {
                providerData(it.intervalsForDuration(durationMs))
            }
            val existing = exact.intervals.mapNotNull(::skipCategory).toSet()
            val merged = exact.intervals + fallback.intervals.filter { skipCategory(it) !in existing }
            if (fallback.status == SkipLookupStatus.FAILED) {
                SkipProviderData(merged, status = SkipLookupStatus.FAILED)
            } else providerData(merged)
        }

    suspend fun animeSkip(anilist: String, episode: Int, durationMs: Long, clientId: String): SkipProviderData =
        cached("animeskip:$anilist:$episode:$durationMs:${clientId.hashCode()}") {
            lookupAnimeSkip(anilist, episode, durationMs, clientId)
        }

    private suspend fun lookupAnimeSkip(
        anilist: String, episode: Int, durationMs: Long, clientId: String,
    ): SkipProviderData {
        val key = "$anilist:${clientId.hashCode()}"
        val ids = showIds[key] ?: when (val result = SkipIntroApi.queryAnimeSkip(
            clientId, "{ findShowsByExternalId(service: ANILIST, serviceId: \"$anilist\") { id } }",
        )) {
            is SkipApiResult.Data -> result.value.data?.findShowsByExternalId.orEmpty().map { it.id }
                .also { if (it.isNotEmpty()) showIds.put(key, it) }
            SkipApiResult.Missing -> return SkipProviderData()
            is SkipApiResult.Failed -> return SkipProviderData(status = SkipLookupStatus.FAILED)
        }
        var failed = false
        val matching = mutableListOf<AnimeSkipEpisode>()
        for (id in ids) {
            // JSON-encode the external ID rather than interpolating untrusted text into GraphQL.
            val quoted = kotlinx.serialization.json.JsonPrimitive(id).toString()
            val query = "{ findEpisodesByShowId(showId: $quoted) { season number baseDuration timestamps { at type { name } } } }"
            when (val result = SkipIntroApi.queryAnimeSkip(clientId, query)) {
                is SkipApiResult.Data -> matching += result.value.data?.findEpisodesByShowId.orEmpty()
                SkipApiResult.Missing -> Unit
                is SkipApiResult.Failed -> failed = true
            }
        }
        val intervals = matchingAnimeSkipEpisodes(matching, episode, durationMs).bestSkipIntervals()
        return if (failed) SkipProviderData(intervals, status = SkipLookupStatus.FAILED) else providerData(intervals)
    }

    private suspend fun cached(key: String, request: suspend () -> SkipProviderData): SkipProviderData {
        cache[key]?.let { return it }
        val result = try {
            request()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            SkipProviderData(status = SkipLookupStatus.FAILED)
        }
        if (result.status != SkipLookupStatus.FAILED) {
            if (result.complete) cache.put(key, result)
            else cache.put(key, result, incompleteSkipLookupTtl)
        }
        return result
    }

    fun clearCache() {
        cache.clear()
        showIds.clear()
    }
}
