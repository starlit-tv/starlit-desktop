package com.nuvio.app.features.player.skip

import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.tmdb.TmdbService
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Internal playback supplies the real duration and receives candidates incrementally. */
data class SkipPlaybackLookup(
    val awaitDurationMs: suspend () -> Long,
    val publish: (List<SkipInterval>) -> Unit,
)

object SkipIntroRepository {
    /** External players use the same lookup but receive only bounded, preferred intervals. */
    suspend fun getSkipIntervalsForContent(
        mediaType: String?,
        contentId: String?,
        videoId: String?,
        metadataImdbId: String?,
        season: Int?,
        episode: Int?,
        requireSkipIntroEnabled: Boolean = true,
        playback: SkipPlaybackLookup? = null,
    ): List<SkipInterval> = coroutineScope {
        if (requireSkipIntroEnabled && !PlayerSettingsRepository.uiState.value.skipIntroEnabled) {
            return@coroutineScope emptyList()
        }
        val movie = mediaType.equals("movie", ignoreCase = true)
        val session = SkipLookupSession(movie, playback?.publish)
        val duration = async { playback?.awaitDurationMs?.invoke() ?: 0L }
        if (movie) {
            val imdb = resolveMovieSkipImdbId(
                contentId, videoId,
                resolveTmdb = { TmdbService.tmdbToImdb(it, "movie") },
                resolveAnime = { source, id -> SimklIdResolver.resolveIds(source, id)?.imdb },
                metadataImdbId = metadataImdbId,
            )
            if (imdb != null) fetchTitle(imdb, null, null, duration, session)
        } else {
            val direct = resolveContentSkipIntervalLookup(videoId, contentId, season, episode)
            when (direct) {
                is SkipIntervalLookup.Imdb -> fetchImdb(direct, duration, session)
                is SkipIntervalLookup.Mal -> fetchDirectAnime(
                    "mal", direct.malId, direct.episode, contentId, videoId, metadataImdbId,
                    season, episode, duration, session,
                )
                is SkipIntervalLookup.Kitsu -> fetchDirectAnime(
                    "kitsu", direct.kitsuId, direct.episode, contentId, videoId, metadataImdbId,
                    season, episode, duration, session,
                )
                null -> {
                    val imdb = resolveContentSkipImdbId(
                        contentId, videoId, metadataImdbId,
                        resolveTmdb = { TmdbService.tmdbToImdb(it, "series") },
                        resolveAnime = { source, id -> SimklIdResolver.resolveIds(source, id)?.imdb },
                    )
                    val lookup = resolveContentSkipIntervalLookup(videoId, contentId, season, episode, imdb)
                    if (lookup is SkipIntervalLookup.Imdb) fetchImdb(lookup, duration, session)
                }
            }
        }
        // No resolved identity should leave an otherwise idle duration waiter alive.
        duration.cancel()
        val candidates = session.candidates()
        if (playback == null) candidates.selectPreferredSkipIntervals() else candidates
    }

    private suspend fun fetchTitle(
        imdb: String, season: Int?, episode: Int?, duration: Deferred<Long>, session: SkipLookupSession,
    ) = coroutineScope {
        if (IntroDbConfig.URL.isNotBlank()) launch {
            session.update("introdb", SkipProviderQueries.introDb(imdb, season, episode))
        }
        launch {
            session.update("theintrodb", SkipProviderQueries.theIntroDb(imdb, season, episode, duration.await()))
        }
        Unit
    }

    private suspend fun fetchImdb(
        lookup: SkipIntervalLookup.Imdb, duration: Deferred<Long>, session: SkipLookupSession,
    ) = coroutineScope {
        launch { fetchTitle(lookup.imdbId, lookup.season, lookup.episode, duration, session) }
        val simkl = SimklIdResolver.resolveIdsForImdbEpisode(lookup.imdbId, lookup.season, lookup.episode)
        val mapping = simkl?.let { SimklIdResolver.getEpisodeMapping(it.simklId, it.type) }.orEmpty()
        val mappedEpisode = resolveAnimeLocalEpisode(mapping, lookup.season, lookup.episode, simkl?.tvdbSeason)
        val publicIds = if (mapping.isEmpty() && (mappedEpisode == null || simkl?.mal == null || simkl.anilist == null)) {
            AnimeIdResolver.resolveImdbSeason(lookup.imdbId, lookup.season)
        } else null
        val mal = simkl?.mal?.takeIf { mappedEpisode != null } ?: publicIds?.mal
        val anilist = simkl?.anilist?.takeIf { mappedEpisode != null } ?: publicIds?.anilist
        val malEpisode = if (mal == simkl?.mal && mappedEpisode != null) mappedEpisode else lookup.episode
        val anilistEpisode = if (anilist == simkl?.anilist && mappedEpisode != null) mappedEpisode else lookup.episode
        if (mal != null) launch {
            session.update("aniskip", SkipProviderQueries.aniSkip(mal, malEpisode, duration.await()))
        }
        if (anilist != null) launch { fetchAnimeSkip(anilist, anilistEpisode, duration, session) }
        Unit
    }

    private suspend fun fetchDirectAnime(
        source: String, id: String, localEpisode: Int,
        contentId: String?, videoId: String?, metadataImdbId: String?,
        season: Int?, episode: Int?, duration: Deferred<Long>, session: SkipLookupSession,
    ) = coroutineScope {
        val simkl = async { SimklIdResolver.resolveIds(source, id) }
        launch {
            val mal = if (source == "mal") id else simkl.await()?.mal ?: AnimeIdResolver.resolveKitsuMalId(id)
            if (mal != null) session.update("aniskip", SkipProviderQueries.aniSkip(mal, localEpisode, duration.await()))
        }
        launch {
            simkl.await()?.anilist?.let { fetchAnimeSkip(it, localEpisode, duration, session) }
        }
        launch {
            val ids = simkl.await()
            val imdb = resolveContentSkipImdbId(
                contentId, videoId, metadataImdbId,
                resolveTmdb = { TmdbService.tmdbToImdb(it, "series") },
                resolveAnime = { _, _ -> ids?.imdb },
            ) ?: return@launch
            val mapping = ids?.let { SimklIdResolver.getEpisodeMapping(it.simklId, it.type) }.orEmpty()
            val mapped = mapping.filter { it.animeEpisode == localEpisode }.distinct().singleOrNull()
            if (mapped != null) {
                fetchTitle(imdb, mapped.tvdbSeason, mapped.tvdbEpisode, duration, session)
            } else if (mapping.isEmpty() && season != null && episode != null &&
                (ids?.tvdbSeason == season || metadataImdbId == imdb)
            ) {
                fetchTitle(imdb, season, episode, duration, session)
            }
        }
        Unit
    }

    private suspend fun fetchAnimeSkip(
        anilist: String, episode: Int, duration: Deferred<Long>, session: SkipLookupSession,
    ) {
        val settings = PlayerSettingsRepository.uiState.value
        val clientId = settings.animeSkipClientId.trim()
        if (!settings.animeSkipEnabled || clientId.isBlank()) return
        session.update("animeskip", SkipProviderQueries.animeSkip(anilist, episode, duration.await(), clientId))
    }

    internal fun mergeByPriority(
        introDb: List<SkipInterval>, animeSkip: List<SkipInterval>, aniSkip: List<SkipInterval>,
    ): List<SkipInterval> = prioritizeEpisodeCandidates(introDb, animeSkip, aniSkip).selectPreferredSkipIntervals()

    internal fun mergeMovieSkipIntervals(
        introDb: List<SkipInterval>, theIntroDb: List<SkipInterval>,
    ): List<SkipInterval> = (introDb + theIntroDb).selectPreferredSkipIntervals()

    suspend fun submitIntro(
        imdbId: String, season: Int, episode: Int, startSec: Double, endSec: Double, segmentType: String,
    ): Boolean {
        val settings = PlayerSettingsRepository.uiState.value
        val apiKey = settings.introDbApiKey.trim()
        if (!settings.introSubmitEnabled || apiKey.isBlank()) return false
        val request = SubmitIntroRequest(
            imdbId = imdbId,
            season = season,
            episode = episode,
            startSec = startSec,
            endSec = endSec,
            startMs = (startSec * 1000).toLong(),
            endMs = (endSec * 1000).toLong(),
            segmentType = segmentType,
        )
        return SkipIntroApi.submitIntro(apiKey, request).also { if (it) SkipProviderQueries.clearCache() }
    }

    suspend fun verifyIntroDbApiKey(apiKey: String): Boolean = SkipIntroApi.verifyIntroDbApiKey(apiKey.trim())

    fun clearCache() {
        SkipProviderQueries.clearCache()
        SimklIdResolver.clearCache()
        AnimeIdResolver.clearCache()
    }
}

private class SkipLookupSession(
    private val movie: Boolean,
    private val publish: ((List<SkipInterval>) -> Unit)?,
) {
    private val mutex = Mutex()
    private val results = mutableMapOf<String, SkipProviderData>()

    suspend fun update(provider: String, result: SkipProviderData) = mutex.withLock {
        results[provider] = result
        publish?.invoke(candidates())
    }

    fun candidates(): List<SkipInterval> {
        val title = results["introdb"]?.intervals.orEmpty() + results["theintrodb"]?.intervals.orEmpty()
        return if (movie) title else prioritizeEpisodeCandidates(
            title, results["animeskip"]?.intervals.orEmpty(), results["aniskip"]?.intervals.orEmpty(),
        )
    }
}

internal fun resolveAnimeLocalEpisode(
    mapping: List<SimklIdResolver.EpisodeMapping>, season: Int, episode: Int, verifiedSeason: Int?,
): Int? {
    val exact = mapping.filter { it.tvdbSeason == season && it.tvdbEpisode == episode }.distinct().singleOrNull()
    if (exact != null) return exact.animeEpisode
    return episode.takeIf { mapping.isEmpty() && verifiedSeason == season }
}

internal suspend fun resolveMovieSkipImdbId(
    contentId: String?,
    videoId: String?,
    resolveTmdb: suspend (Int) -> String?,
    resolveAnime: suspend (String, String) -> String?,
    metadataImdbId: String? = null,
): String? = resolveContentSkipImdbId(contentId, videoId, metadataImdbId, resolveTmdb, resolveAnime)

internal suspend fun resolveContentSkipImdbId(
    contentId: String?,
    videoId: String?,
    metadataImdbId: String?,
    resolveTmdb: suspend (Int) -> String?,
    resolveAnime: suspend (String, String) -> String?,
): String? {
    val ids = listOfNotNull(contentId, metadataImdbId, videoId).map(String::trim).distinct()
    val imdbPattern = Regex("tt[0-9]+")
    ids.map { it.substringBefore(':') }.firstOrNull { imdbPattern.matches(it) }?.let { return it }
    return ids.firstNotNullOfOrNull { id ->
        val parts = id.split(':')
        val value = parts.getOrNull(1)?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: return@firstNotNullOfOrNull null
        when (parts.first().lowercase()) {
            "tmdb", "movie", "series", "tv" ->
                value.toIntOrNull()?.takeIf { it > 0 }?.let { resolveTmdb(it) }
            "mal", "kitsu" -> resolveAnime(parts.first().lowercase(), value)
            else -> null
        }?.trim()?.takeIf { imdbPattern.matches(it) }
    }
}
