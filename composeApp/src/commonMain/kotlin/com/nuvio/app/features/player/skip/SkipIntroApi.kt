package com.nuvio.app.features.player.skip

import kotlinx.serialization.json.Json
import kotlinx.coroutines.CancellationException

internal object SkipIntroApi {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private const val ANISKIP_BASE = "https://api.aniskip.com/v2/"
    private const val ANIMESKIP_BASE = "https://api.anime-skip.com/"
    private const val THEINTRODB_BASE = "https://api.theintrodb.org/v4"

    suspend fun getTheIntroDbSegments(
        imdbId: String,
        season: Int? = null,
        episode: Int? = null,
        durationMs: Long = 0,
    ): SkipApiResult<TheIntroDbMediaResponse> = SkipProviderTransport.read(
        theIntroDbMediaUrl(THEINTRODB_BASE, imdbId, season, episode, durationMs),
    ) { json.decodeFromString<TheIntroDbMediaResponse>(it) }

    // --- IntroDb ---

    suspend fun getIntroDbMovieSegments(imdbId: String): SkipApiResult<IntroDbSegmentsResponse> {
        val baseUrl = IntroDbConfig.URL.trimEnd('/')
        if (baseUrl.isBlank()) return SkipApiResult.Missing
        return SkipProviderTransport.read(introDbMovieSegmentsUrl(baseUrl, imdbId)) {
            json.decodeFromString<IntroDbSegmentsResponse>(it)
        }
    }

    suspend fun getIntroDbSegments(
        imdbId: String,
        season: Int,
        episode: Int,
    ): SkipApiResult<IntroDbSegmentsResponse> {
        val baseUrl = IntroDbConfig.URL.trimEnd('/')
        if (baseUrl.isBlank()) return SkipApiResult.Missing
        val url = "$baseUrl/segments?imdb_id=$imdbId&season=$season&episode=$episode"
        return SkipProviderTransport.read(url) { json.decodeFromString<IntroDbSegmentsResponse>(it) }
    }

    suspend fun submitIntro(
        apiKey: String,
        request: SubmitIntroRequest,
    ): Boolean {
        val baseUrl = IntroDbConfig.URL.trimEnd('/')
        if (baseUrl.isBlank() || apiKey.isBlank()) return false
        val url = "$baseUrl/submit"
        val body = json.encodeToString(SubmitIntroRequest.serializer(), request)
        val headers = mapOf(
            "Authorization" to "Bearer $apiKey",
            "Content-Type" to "application/json"
        )
        return try {
            val response = com.nuvio.app.features.addons.httpRequestRaw(
                method = "POST",
                url = url,
                headers = headers,
                body = body
            )
            response.status == 200 || response.status == 201
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    suspend fun verifyIntroDbApiKey(apiKey: String): Boolean {
        val baseUrl = IntroDbConfig.URL.trimEnd('/')
        if (baseUrl.isBlank() || apiKey.isBlank()) return false
        val url = "$baseUrl/submit"
        val headers = mapOf(
            "Authorization" to "Bearer $apiKey",
            "Content-Type" to "application/json"
        )
        return try {
            val response = com.nuvio.app.features.addons.httpRequestRaw(
                method = "POST",
                url = url,
                headers = headers,
                body = "{}"
            )
            
            // 400 means Auth passed but payload was empty/invalid -> Key is Valid
            if (response.status == 400) return true
            
            // 200/201 would also mean valid (though unexpected with empty body)
            if (response.status == 200 || response.status == 201) return true
            
            // Explicitly handle auth failures
            if (response.status == 401 || response.status == 403) return false
            
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    // --- AniSkip ---

    suspend fun getAniSkipTimes(
        malId: String,
        episode: Int,
        durationMs: Long = 0,
    ): SkipApiResult<AniSkipResponse> = SkipProviderTransport.read(
        aniSkipTimesUrl(ANISKIP_BASE, malId, episode, durationMs),
    ) { json.decodeFromString<AniSkipResponse>(it) }

    // --- Anime-Skip GraphQL ---

    suspend fun queryAnimeSkip(clientId: String, graphqlQuery: String): SkipApiResult<AnimeSkipGraphqlResponse> {
        val body = json.encodeToString(
            kotlinx.serialization.json.JsonObject.serializer(),
            kotlinx.serialization.json.buildJsonObject {
                put("query", kotlinx.serialization.json.JsonPrimitive(graphqlQuery))
            }
        )
        val headers = mapOf(
            "X-Client-ID" to clientId,
            "Content-Type" to "application/json",
        )
        return SkipProviderTransport.read(ANIMESKIP_BASE + "graphql", headers, body) {
            json.decodeFromString<AnimeSkipGraphqlResponse>(it).also { response ->
                require(response.data != null && response.errors.isNullOrEmpty())
            }
        }
    }
}

internal fun introDbMovieSegmentsUrl(baseUrl: String, imdbId: String): String =
    "${baseUrl.trimEnd('/')}/segments?imdb_id=$imdbId&is_movie=true"

internal fun aniSkipTimesUrl(baseUrl: String, malId: String, episode: Int, durationMs: Long): String =
    "${baseUrl.trimEnd('/')}/skip-times/$malId/$episode?types=op&types=ed&types=recap&types=mixed-op&types=mixed-ed&episodeLength=${durationMs.coerceAtLeast(0) / 1000.0}"

internal fun theIntroDbMediaUrl(
    baseUrl: String, imdbId: String, season: Int?, episode: Int?, durationMs: Long = 0,
): String =
    buildString {
        append("${baseUrl.trimEnd('/')}/media?imdb_id=")
        append(imdbId)
        if (season != null && episode != null) {
            append("&season=")
            append(season)
            append("&episode=")
            append(episode)
        }
        if (durationMs > 0) {
            append("&duration_ms=")
            append(durationMs)
            append("&details=true&merge_unknown=false")
        }
    }
