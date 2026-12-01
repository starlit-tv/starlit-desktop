package com.nuvio.app.features.player.skip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalFingerprintSafetyTest {
    @Test
    fun localMarkersAreManualOnlyAndCannotAdvanceToPostCredits() {
        val local = SkipInterval(1_020.0, 1_070.0, "outro", LOCAL_FINGERPRINT_PROVIDER)
        val scene = SkipInterval(1_100.0, 1_150.0, "post-credits", "introdb")
        assertFalse(local.shouldAutoSkip(AutoSkipSegmentType.entries.toSet()))
        assertEquals(InternalSkipAction(1_070_000L, false), local.internalSkipAction(listOf(local, scene), 1_200_000L))
        assertFalse(PlayerNextEpisodeRules.shouldAutomaticallyPlayNextEpisode(
            positionMs = 1_025_000L,
            durationMs = 1_200_000L,
            skipIntervals = listOf(local),
            thresholdMode = NextEpisodeThresholdMode.MINUTES_BEFORE_END,
            thresholdPercent = 95f,
            thresholdMinutesBeforeEnd = 1f,
        ))
    }

    @Test
    fun confirmedFingerprintCanSkipOnlyTheMatchedInterval() {
        val local = SkipInterval(1_020.0, 1_070.0, "outro", LOCAL_FINGERPRINT_CONFIRMED_PROVIDER)
        val scene = SkipInterval(1_100.0, 1_150.0, "post-credits", "introdb")
        assertTrue(local.shouldAutoSkip(setOf(AutoSkipSegmentType.OUTRO)))
        assertFalse(local.shouldAutoSkip(setOf(AutoSkipSegmentType.INTRO)))
        assertEquals(InternalSkipAction(1_070_000L, false),
            local.internalSkipAction(listOf(local, scene), 1_200_000L))
    }
}
