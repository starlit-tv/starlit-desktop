package com.nuvio.app.features.player.skip

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.simkl.SIMKL_API_BASE_URL
import com.nuvio.app.features.simkl.SimklConfig
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal object SimklIdResolver {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class ResolvedIds(
        val simklId: Long,
        val type: String,
        val mal: String? = null,
        val anilist: String? = null,
        val kitsu: String? = null,
        val imdb: String? = null,
        val tvdbSeason: Int? = null
    )

    data class EpisodeMapping(
        val animeEpisode: Int,
        val tvdbSeason: Int,
        val tvdbEpisode: Int
    )

    private val idsCache = SkipLookupCache<String, ResolvedIds>()
    private val episodeCache = SkipLookupCache<String, List<EpisodeMapping>>()
    private val animeSeasonCache = SkipLookupCache<String, List<AnimeSeasonEntry>>()

    private fun commonParams(): String {
        val clientId = SimklConfig.CLIENT_ID
        val appName = SimklConfig.APP_NAME
        return "client_id=$clientId&app-name=$appName&app-version=1.0"
    }

    suspend fun resolveIds(source: String, id: String, contentTypeHint: String? = null): ResolvedIds? {
        val cacheKey = if (contentTypeHint != null) "$source:$id:$contentTypeHint" else "$source:$id"
        idsCache[cacheKey]?.let { return it }
        if (SimklConfig.CLIENT_ID.isBlank()) return null

        return try {
            val searchText = httpGetText("$SIMKL_API_BASE_URL/search/id?$source=$id&${commonParams()}", 4_000L)
            val results = json.parseToJsonElement(searchText).jsonArray
            if (results.isEmpty()) return null

            val matchedResult = if (contentTypeHint != null) {
                val expectedTypes = when (contentTypeHint.lowercase()) {
                    "movie", "film" -> setOf("movie")
                    "series", "tv", "show", "tvshow" -> setOf("show", "tv")
                    "anime" -> setOf("anime")
                    else -> emptySet()
                }
                results.firstOrNull { entry ->
                    val t = entry.jsonObject["type"]?.jsonPrimitive?.content
                    t != null && t in expectedTypes
                } ?: results[0]
            } else {
                results[0]
            }

            val simklId = matchedResult.jsonObject["ids"]?.jsonObject?.get("simkl")?.jsonPrimitive?.longOrNull ?: return null

            val type = matchedResult.jsonObject["type"]?.jsonPrimitive?.content ?: "anime"
            val mediaType = when (type) {
                "movie" -> "movies"
                "show" -> "tv"
                else -> "anime"
            }

            val detailsText = httpGetText("$SIMKL_API_BASE_URL/$mediaType/$simklId?extended=full&${commonParams()}", 4_000L)
            val details = json.parseToJsonElement(detailsText).jsonObject
            val ids = details["ids"]?.jsonObject

            ResolvedIds(
                simklId = simklId,
                type = mediaType,
                mal = ids?.get("mal")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                anilist = ids?.get("anilist")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                kitsu = ids?.get("kitsu")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                imdb = ids?.get("imdb")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                tvdbSeason = details["season"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
            ).also { idsCache.put(cacheKey, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getEpisodeMapping(simklId: Long, type: String = "anime"): List<EpisodeMapping> {
        val key = "$type:$simklId"
        episodeCache[key]?.let { return it }
        if (SimklConfig.CLIENT_ID.isBlank()) return emptyList()

        return try {
            val text = httpGetText("$SIMKL_API_BASE_URL/$type/episodes/$simklId?${commonParams()}", 4_000L)
            val episodes = json.parseToJsonElement(text).jsonArray
            val mapping = mutableListOf<EpisodeMapping>()
            for (ep in episodes) {
                val obj = ep.jsonObject
                val epNum = obj["episode"]?.jsonPrimitive?.intOrNull ?: continue
                val tvdb = obj["tvdb"]?.jsonObject ?: continue
                val tvdbSeason = tvdb["season"]?.jsonPrimitive?.intOrNull ?: continue
                val tvdbEpisode = tvdb["episode"]?.jsonPrimitive?.intOrNull ?: continue
                if (epNum > 0 && tvdbSeason > 0 && tvdbEpisode > 0) {
                    mapping.add(EpisodeMapping(epNum, tvdbSeason, tvdbEpisode))
                }
            }
            mapping.also { if (it.isNotEmpty()) episodeCache.put(key, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun resolveEpisodeTvdb(source: String, id: String, episode: Int): Pair<Int, Int>? {
        val ids = resolveIds(source, id) ?: return null
        val entry = getEpisodeMapping(ids.simklId, ids.type).filter { it.animeEpisode == episode }.distinct().singleOrNull()
        return entry?.let { it.tvdbSeason to it.tvdbEpisode }
    }

    /**
     * Given an IMDB ID and a TVDB-style season+episode, resolve the anime-specific IDs
     * (MAL, AniList, Kitsu) for the correct season entry.
     */
    suspend fun resolveIdsForImdbEpisode(
        imdbId: String,
        season: Int,
        episode: Int
    ): ResolvedIds? {
        val base = resolveIds("imdb", imdbId) ?: return null
        if (base.type != "anime") return base

        val baseMapping = getEpisodeMapping(base.simklId, base.type)
        if (baseMapping.any { it.tvdbSeason == season && it.tvdbEpisode == episode }) return base

        // A TV season can contain multiple cours. Select a sibling by an exact
        // episode mapping rather than blindly returning the first matching season.
        val siblings = resolveSeasonSimklIds(base.simklId, base.type, season)
        val candidateIds = (siblings + listOfNotNull(base.simklId.takeIf { base.tvdbSeason == season })).distinct()
        val exact = candidateIds.filter { id ->
            val mapping = if (id == base.simklId) baseMapping else getEpisodeMapping(id, base.type)
            mapping.any { it.tvdbSeason == season && it.tvdbEpisode == episode }
        }.singleOrNull()
        if (exact != null) return if (exact == base.simklId) base else resolveIdsBySimklId(exact, base.type)
        // No exact mapping: only a single verified season with no mapping can
        // reasonably use local numbering. Never return an unrelated base season.
        val single = candidateIds.singleOrNull() ?: return null
        val mapping = if (single == base.simklId) baseMapping else getEpisodeMapping(single, base.type)
        if (mapping.isNotEmpty()) return null
        return if (single == base.simklId) base else resolveIdsBySimklId(single, base.type)
    }

    private suspend fun resolveSeasonSimklIds(parentSimklId: Long, type: String, tvdbSeason: Int): List<Long> {
        val cacheKey = "anime_seasons:$parentSimklId"
        animeSeasonCache[cacheKey]?.let { seasons ->
            return seasons.filter { it.tvdbSeason == tvdbSeason }.map { it.simklId }.distinct()
        }

        return try {
            val text = httpGetText(
                "$SIMKL_API_BASE_URL/$type/$parentSimklId?extended=full_anime_seasons&${commonParams()}", 4_000L
            )
            val details = json.parseToJsonElement(text).jsonObject
            val seasonsArray = details["mapped_tvdb_seasons"]?.jsonArray ?: return emptyList()

            val seasons = mutableListOf<AnimeSeasonEntry>()
            for (entry in seasonsArray) {
                val obj = entry.jsonObject
                val simklId = obj["simkl_id"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 } ?: continue
                val mappedSeason = obj["tvdb_season"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 } ?: continue
                seasons.add(AnimeSeasonEntry(simklId, mappedSeason))
            }
            if (seasons.isNotEmpty()) animeSeasonCache.put(cacheKey, seasons)
            seasons.filter { it.tvdbSeason == tvdbSeason }.map { it.simklId }.distinct()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun resolveIdsBySimklId(simklId: Long, type: String): ResolvedIds? {
        val cacheKey = "simkl:$simklId"
        idsCache[cacheKey]?.let { return it }

        return try {
            val text = httpGetText("$SIMKL_API_BASE_URL/$type/$simklId?extended=full&${commonParams()}", 4_000L)
            val details = json.parseToJsonElement(text).jsonObject
            val ids = details["ids"]?.jsonObject

            ResolvedIds(
                simklId = simklId,
                type = type,
                mal = ids?.get("mal")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                anilist = ids?.get("anilist")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                kitsu = ids?.get("kitsu")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                imdb = ids?.get("imdb")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() },
                tvdbSeason = details["season"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
            ).also { idsCache.put(cacheKey, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    fun clearCache() {
        idsCache.clear()
        episodeCache.clear()
        animeSeasonCache.clear()
    }
}

private data class AnimeSeasonEntry(val simklId: Long, val tvdbSeason: Int)
