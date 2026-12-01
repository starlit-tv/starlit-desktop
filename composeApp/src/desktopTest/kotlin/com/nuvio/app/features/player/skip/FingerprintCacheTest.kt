package com.nuvio.app.features.player.skip

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FingerprintCacheTest {
    private val now = 1_800_000_000_000L
    private val scope = fingerprintDigest("profile-a")
    private val series = fingerprintDigest("series-a")
    private val step = ChromaprintMatcher.POINT_SECONDS

    @Test
    fun roundTripAndCorruptionAreBounded() {
        val window = window(1, points(1, 800))
        val encoded = FingerprintCacheCodec.encode(listOf(window))
        val result = FingerprintCacheCodec.decode(encoded).single()
        assertEquals(window.key, result.key)
        assertContentEquals(window.points, result.points)
        assertEquals(window.anchor, result.anchor)
        assertTrue(FingerprintCacheCodec.decode(encoded.dropLast(12)).isEmpty())
        assertTrue(FingerprintCacheCodec.decode("A".repeat(1_200_001)).isEmpty())
    }

    @Test
    fun cacheIsPersistentBoundedScopedAndExpires() {
        var payload: String? = null
        var clock = now
        val cache = FingerprintCache({ payload }, { payload = it }, { clock })
        for (episode in 1..70) cache.put(window(episode, points(episode, 400))) { true }
        assertEquals(64, FingerprintCacheCodec.decode(payload).size)
        val current = window(70, points(70, 400))
        val reopened = FingerprintCache({ payload }, { payload = it }, { clock })
        assertNotNull(reopened.exact(current.key, current.durationMs))
        assertNull(reopened.exact(current.key.copy(scope = fingerprintDigest("other profile")), current.durationMs))
        assertNull(reopened.exact(current.key.copy(source = fingerprintDigest("changed file")), current.durationMs))
        assertNull(reopened.exact(current.key, current.durationMs + 2_000))
        assertTrue(reopened.neighbors(current.key).all { it.key.episode in 67..69 })
        reopened.put(window(71, points(71, 400))) { false }
        assertNull(reopened.exact(window(71, points(71, 400)).key, current.durationMs))
        clock += FingerprintCache.MAX_AGE_MS + 1
        assertNull(reopened.exact(current.key, current.durationMs))
    }

    @Test
    fun deletionRemovesOnlyTheMatchingProfile() {
        var payload: String? = null
        val cache = FingerprintCache({ payload }, { payload = it }, { now })
        val one = window(1, points(1, 400))
        val two = one.copy(key = one.key.copy(scope = fingerprintDigest("second")))
        cache.put(one) { true }
        cache.put(two) { true }
        cache.removeScope(scope)
        assertNull(cache.exact(one.key, one.durationMs))
        assertNotNull(cache.exact(two.key, two.durationMs))
    }

    @Test
    fun automaticSkipRequiresTwoIndependentTrustedAnchors() {
        val theme = points(6, 480)
        val current = window(3, points(1, 120) + theme + points(2, 400))
        val first = window(2, points(3, 240) + theme + points(4, 400),
            anchor = ChromaprintMatcher.Match(240 * step, 720 * step))
        val second = window(4, points(5, 80) + theme + points(8, 400),
            anchor = ChromaprintMatcher.Match(80 * step, 560 * step))
        val weak = assertNotNull(FingerprintConsensus.resolve(current, listOf(first)))
        assertEquals(LOCAL_FINGERPRINT_PROVIDER, weak.provider)
        assertFalse(weak.shouldAutoSkip(setOf(AutoSkipSegmentType.INTRO)))
        val strong = assertNotNull(FingerprintConsensus.resolve(current, listOf(first, second)))
        assertEquals(LOCAL_FINGERPRINT_CONFIRMED_PROVIDER, strong.provider)
        assertTrue(strong.shouldAutoSkip(setOf(AutoSkipSegmentType.INTRO)))
        assertFalse(strong.shouldAutoSkip(setOf(AutoSkipSegmentType.OUTRO)))
        assertTrue(strong.startTime > 120 * step)
        assertTrue(strong.endTime < 600 * step)
        val duplicate = assertNotNull(FingerprintConsensus.resolve(current, listOf(first, first)))
        assertEquals(LOCAL_FINGERPRINT_PROVIDER, duplicate.provider)
        val wrongProfile = second.copy(key = second.key.copy(scope = fingerprintDigest("other")))
        assertEquals(LOCAL_FINGERPRINT_PROVIDER,
            FingerprintConsensus.resolve(current, listOf(first, wrongProfile))?.provider)
    }

    @Test
    fun conflictingRegionsAndDifferentTracksDoNotTriggerSkip() {
        val intro = points(6, 300)
        val other = points(7, 300)
        val current = window(3, points(1, 100) + intro + points(2, 100) + other + points(3, 100))
        val refA = window(2, points(4, 120) + intro + points(5, 400))
        val refB = window(4, points(8, 120) + other + points(9, 400))
        assertNull(FingerprintConsensus.resolve(current, listOf(refA, refB)))
        assertNull(FingerprintConsensus.resolve(current, listOf(refA.copy(key = refA.key.copy(audioOrdinal = 1)))))
    }

    private fun window(
        episode: Int, points: IntArray, anchor: ChromaprintMatcher.Match? = null,
    ) = FingerprintWindow(FingerprintKey(scope, series, episode, fingerprintDigest("source", episode.toString()), 0, false),
        1_200_000L, 0.0, points, now, anchor)

    private fun points(seed: Int, count: Int): IntArray = Random(seed).let { rng ->
        IntArray(count) { rng.nextInt() }
    }
}
