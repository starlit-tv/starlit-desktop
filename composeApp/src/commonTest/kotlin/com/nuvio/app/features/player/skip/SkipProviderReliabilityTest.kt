package com.nuvio.app.features.player.skip

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TestTimeSource
import kotlin.time.Duration.Companion.seconds

class SkipProviderReliabilityTest {
    @Test
    fun invalidPreferredEndingDoesNotDiscardValidFallback() {
        val primary = SkipInterval(1320.0, 1440.0, "outro", "introdb")
        val alternative = SkipInterval(1300.0, 1410.0, "ed", "aniskip")
        val candidates = prioritizeEpisodeCandidates(listOf(primary), emptyList(), listOf(alternative))
        assertEquals(listOf(primary, alternative), candidates)
        assertEquals(listOf(alternative), resolvePlaybackSkipIntervals(candidates, emptyList(), 1420_000, false))
        assertEquals(listOf(primary), resolvePlaybackSkipIntervals(candidates, emptyList(), 1450_000, false))
    }

    @Test
    fun namedChaptersAndPostCreditsRemainAuthoritative() {
        val credits = SkipInterval(1300.0, 1400.0, "ed", "aniskip")
        val chapters = listOf(
            PlaybackChapter(0.0, "Episode"), PlaybackChapter(1320.0, "Ending"),
            PlaybackChapter(1370.0, "Post Credits Scene"),
        )
        val result = resolvePlaybackSkipIntervals(listOf(credits), chapters, 1400_000, false)
        assertEquals(listOf("outro", "post-credits"), result.map { it.type })
        assertEquals(1370.0, result.first().endTime)
    }

    @Test
    fun providerQueriesRequestMatchingDurationWithoutChangingExternalPlayerQueries() {
        assertTrue(aniSkipTimesUrl("https://example.test/v2", "123", 4, 1420_500).endsWith("episodeLength=1420.5"))
        assertTrue(aniSkipTimesUrl("https://example.test/v2/", "123", 4, 0).endsWith("episodeLength=0.0"))
        assertEquals(
            "https://example.test/v4/media?imdb_id=tt1234567&season=1&episode=2&duration_ms=1420500&details=true&merge_unknown=false",
            theIntroDbMediaUrl("https://example.test/v4", "tt1234567", 1, 2, 1420_500),
        )
    }

    @Test
    fun episodeLengthFiltersClearlyDifferentAnimeCuts() {
        val response = AniSkipResponse(true, listOf(
            AniSkipResult(AniSkipInterval(30.0, 120.0), "op", episodeLength = 1420.0),
            AniSkipResult(AniSkipInterval(140.0, 230.0), "op", episodeLength = 1550.0),
        ))
        assertEquals(30.0, response.intervalsForDuration(1420_000).single().startTime)
        assertTrue(response.intervalsForDuration(1200_000).isEmpty())
        assertEquals(2, response.intervalsForDuration(0).size)
    }

    @Test
    fun openEndedCreditsNeedMatchingCutAndNeverSkipPreview() {
        val payload = TheIntroDbMediaResponse(
            credits = listOf(TheIntroDbSegment(1320_000, null)),
            preview = listOf(TheIntroDbSegment(1390_000, null)),
            groupDurationMs = 1420_000,
        )
        assertTrue(payload.skipIntervals(false).isEmpty())
        assertTrue(payload.skipIntervals(false, 1360_000).isEmpty())
        val matched = payload.skipIntervals(false, 1420_000)
        assertEquals(1390.0, matched.first { it.type == "outro" }.endTime)
        assertEquals(1420.0, matched.first { it.type == "post-credits" }.endTime)
    }

    @Test
    fun matchingDurationAloneCannotJustifySkippingUnknownTail() {
        val payload = TheIntroDbMediaResponse(
            credits = listOf(TheIntroDbSegment(1320_000, null)),
            groupDurationMs = 1420_000,
        )
        assertTrue(payload.skipIntervals(false, 1420_000).isEmpty())
        assertTrue(payload.skipIntervals(true, 1420_000).isEmpty())
    }

    @Test
    fun distinguishesNoSubmissionConfirmedAbsenceAndTransportFailure() {
        val json = Json { ignoreUnknownKeys = true }
        val absent = json.decodeFromString<IntroDbSegmentsResponse>(
            """{"no_intro":true,"no_outro":true,"no_recap":true}""",
        ).toProviderData(false)
        assertEquals(SkipLookupStatus.CONFIRMED_ABSENT, absent.status)
        assertTrue(absent.complete)
        val missing = IntroDbSegmentsResponse().toProviderData(false)
        assertEquals(SkipLookupStatus.NO_DATA, missing.status)
        assertFalse(missing.complete)
        assertEquals(SkipApiResult.Missing, skipHttpFailure(404))
        assertEquals(SkipApiResult.Failed(true), skipHttpFailure(503))
        assertEquals(SkipApiResult.Failed(false), skipHttpFailure(429))
    }

    @Test
    fun incompleteCacheExpiresAndCompleteCacheIsBounded() {
        val clock = TestTimeSource()
        val cache = SkipLookupCache<String, String>(clock, capacity = 2)
        cache.put("partial", "intro only", incompleteSkipLookupTtl)
        cache.put("complete", "both")
        clock += 31.seconds
        assertNull(cache["partial"])
        assertEquals("both", cache["complete"])
        cache.put("next", "next")
        cache.put("newest", "newest")
        assertNull(cache["complete"])
        cache.clear()
        assertNull(cache["next"])
    }

    @Test
    fun explicitAnimeEpisodeIdentityAndExactMappingBeatTvNumbering() {
        assertEquals(SkipIntervalLookup.Mal("123", 1), resolveSkipIntervalLookup("mal:123:1", 2, 13))
        assertEquals(SkipIntervalLookup.Kitsu("321", 2), resolveSkipIntervalLookup("kitsu:321:2", 2, 14))
        val mapping = listOf(SimklIdResolver.EpisodeMapping(1, 2, 13))
        assertEquals(1, resolveAnimeLocalEpisode(mapping, 2, 13, 2))
        assertNull(resolveAnimeLocalEpisode(mapping, 2, 14, 2))
        assertNull(resolveAnimeLocalEpisode(emptyList(), 2, 13, 1))
    }

    @Test
    fun duplicateAnimeSkipEpisodeNumbersAcrossSeasonsAreNotGuessed() {
        val first = AnimeSkipEpisode(season = "1", number = "2", baseDuration = 1420.0)
        val second = first.copy(season = "2")
        assertTrue(matchingAnimeSkipEpisodes(listOf(first, second), 2, 1420_000).isEmpty())
        assertEquals(listOf(first), matchingAnimeSkipEpisodes(listOf(first), 2, 1420_000))
        assertTrue(matchingAnimeSkipEpisodes(listOf(first), 2, 1300_000).isEmpty())
    }
}
