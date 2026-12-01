package com.nuvio.app.features.player.skip

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChromaprintMatcherTest {
    @Test
    fun findsTheSharedOpeningAtDifferentOffsetsWithMinorBitErrors() {
        val theme = points(6, 480)
        val left = points(1, 120) + theme + points(2, 400)
        val right = points(3, 240) + theme.mapIndexed { i, point ->
            if (i % 5 == 0) point xor 0x11 else point
        }.toIntArray() + points(4, 600)
        val result = assertNotNull(ChromaprintMatcher.match(left, right, 120.0))
        assertTrue(abs(result.start - 120 * ChromaprintMatcher.POINT_SECONDS) < 0.5)
        assertTrue(abs(result.end - 600 * ChromaprintMatcher.POINT_SECONDS) < 0.5)
    }

    @Test
    fun findsTheSameThemeWithNegativeShift() {
        val theme = points(6, 320)
        val left = points(1, 200) + theme + points(2, 250)
        val right = points(3, 25) + theme + points(4, 250)
        val result = assertNotNull(ChromaprintMatcher.match(left, right, 120.0))
        assertTrue(abs(result.start - 200 * ChromaprintMatcher.POINT_SECONDS) < 0.5)
    }

    @Test
    fun ignoresUnrelatedAudioAndShortJingles() {
        assertNull(ChromaprintMatcher.match(points(1, 1000), points(2, 1000), 120.0))
        val jingle = points(7, 40)
        assertNull(ChromaprintMatcher.match(points(1, 100) + jingle, points(2, 50) + jingle, 120.0))
    }

    @Test
    fun rejectsDuplicateFilesAndLowInformationAudio() {
        val episode = points(4, 2_500)
        assertNull(ChromaprintMatcher.match(episode, episode, 120.0))
        val silence = IntArray(700) { 0x10101010 }
        assertNull(ChromaprintMatcher.match(silence, silence, 120.0))
    }

    @Test
    fun doesNotMergeSparseCoincidencesIntoATheme() {
        val left = points(7, 900)
        val right = points(9, 900)
        left.indices.filter { it % 4 == 0 }.forEach { right[it] = left[it] }
        assertNull(ChromaprintMatcher.match(left, right, 120.0))
    }

    private fun points(seed: Int, count: Int): IntArray = Random(seed).let { rng ->
        IntArray(count) { rng.nextInt() }
    }
}
