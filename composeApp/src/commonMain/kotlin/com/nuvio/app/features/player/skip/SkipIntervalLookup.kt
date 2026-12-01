package com.nuvio.app.features.player.skip

internal sealed interface SkipIntervalLookup {
    data class Imdb(val imdbId: String, val season: Int, val episode: Int) : SkipIntervalLookup
    data class Mal(val malId: String, val episode: Int) : SkipIntervalLookup
    data class Kitsu(val kitsuId: String, val episode: Int) : SkipIntervalLookup
}

internal fun resolveSkipIntervalLookup(
    videoId: String?,
    season: Int?,
    episode: Int?,
    fallbackImdbId: String? = null,
): SkipIntervalLookup? {
    val normalizedId = videoId?.trim().orEmpty()
    val parts = normalizedId.split(':')

    return when {
        normalizedId.startsWith("mal:", ignoreCase = true) -> {
            val malId = parts.getOrNull(1)?.takeIf { it.matches(Regex("[1-9][0-9]*")) } ?: return null
            val embeddedEpisode = parts.takeIf { it.size in 3..4 }?.lastOrNull()?.toIntOrNull()
            val resolvedEpisode = (embeddedEpisode ?: episode)?.takeIf { it > 0 } ?: return null
            SkipIntervalLookup.Mal(malId = malId, episode = resolvedEpisode)
        }

        normalizedId.startsWith("kitsu:", ignoreCase = true) -> {
            val kitsuId = parts.getOrNull(1)?.takeIf { it.matches(Regex("[1-9][0-9]*")) } ?: return null
            val embeddedEpisode = parts.takeIf { it.size in 3..4 }?.lastOrNull()?.toIntOrNull()
            val resolvedEpisode = (embeddedEpisode ?: episode)?.takeIf { it > 0 } ?: return null
            SkipIntervalLookup.Kitsu(kitsuId = kitsuId, episode = resolvedEpisode)
        }

        parts.firstOrNull()?.matches(Regex("tt[0-9]+", RegexOption.IGNORE_CASE)) == true -> {
            val resolvedSeason = (parts.getOrNull(1)?.toIntOrNull() ?: season)?.takeIf { it >= 0 } ?: return null
            val resolvedEpisode = (parts.getOrNull(2)?.toIntOrNull() ?: episode)?.takeIf { it > 0 } ?: return null
            SkipIntervalLookup.Imdb(
                imdbId = parts.first(),
                season = resolvedSeason,
                episode = resolvedEpisode,
            )
        }

        else -> {
            val imdbId = fallbackImdbId?.trim()
                ?.takeIf { it.matches(Regex("tt[0-9]+", RegexOption.IGNORE_CASE)) } ?: return null
            SkipIntervalLookup.Imdb(
                imdbId = imdbId,
                season = season?.takeIf { it >= 0 } ?: return null,
                episode = episode?.takeIf { it > 0 } ?: return null,
            )
        }
    }
}

/**
 * Add-ons may use opaque or TMDB episode IDs even when the parent series has a
 * usable MAL/Kitsu ID. Prefer the episode's explicit identity, then the parent
 * series identity, before falling back to a resolved IMDb ID.
 */
internal fun resolveContentSkipIntervalLookup(
    videoId: String?,
    contentId: String?,
    season: Int?,
    episode: Int?,
    fallbackImdbId: String? = null,
): SkipIntervalLookup? =
    resolveSkipIntervalLookup(videoId, season, episode)
        ?: resolveSkipIntervalLookup(contentId, season, episode)
        ?: resolveSkipIntervalLookup(videoId, season, episode, fallbackImdbId)
