package com.nuvio.app.features.myanimelist

import kotlin.test.*

class MalPlaybackUpdateRulesTest {
    @Test fun thresholdPreferencesAreClampedAndSnappedToFivePercentSteps() {
        assertEquals(80, normalizeMalPlaybackUpdateThresholdPercent(-1))
        assertEquals(80, normalizeMalPlaybackUpdateThresholdPercent(55))
        assertEquals(80, normalizeMalPlaybackUpdateThresholdPercent(82))
        assertEquals(85, normalizeMalPlaybackUpdateThresholdPercent(83))
        assertEquals(95, normalizeMalPlaybackUpdateThresholdPercent(100))
        assertEquals(85, DefaultMalPlaybackUpdateThresholdPercent)
    }

    @Test fun genuinePlaybackStartsEarlyButSeekingToEndDoesNotComplete() {
        val tracker = MalPlaybackEvidenceTracker()
        tracker.observe(MalPlaybackSample(0, 100_000, true), 0)
        for (i in 1L..4L) tracker.observe(MalPlaybackSample(i * 1_000, 100_000, true), i * 1_000)
        assertTrue(tracker.evidence.watchedMs >= MAL_REWATCH_START_MS)
        tracker.observe(MalPlaybackSample(95_000, 100_000, true), 5_000)
        tracker.observe(MalPlaybackSample(96_000, 100_000, true), 6_000)
        assertEquals(5_000L, tracker.evidence.watchedMs)
        assertFalse(tracker.evidence.qualifiesForCompletion(85))
    }

    @Test fun repeatsPausesAndSourceChangesCannotInflateWatchedTime() {
        val tracker = MalPlaybackEvidenceTracker()
        tracker.observe(MalPlaybackSample(0, 100_000, true), 0)
        tracker.observe(MalPlaybackSample(1_000, 100_000, true), 1_000)
        tracker.observe(MalPlaybackSample(0, 100_000, true), 2_000)
        tracker.observe(MalPlaybackSample(1_000, 100_000, true), 3_000)
        tracker.observe(MalPlaybackSample(90_000, 100_000, false), 4_000)
        tracker.observe(MalPlaybackSample(95_000, 100_000, true), 5_000)
        tracker.resetAnchor()
        tracker.observe(MalPlaybackSample(99_000, 100_000, true), 6_000)
        assertEquals(1_000L, tracker.evidence.watchedMs)
        assertFalse(tracker.evidence.qualifiesForCompletion(80))
        tracker.observe(MalPlaybackSample(0, 120_000, true), 7_000)
        assertEquals(0L, tracker.evidence.watchedMs)
    }

    @Test fun verifiedProgressCanResumeAndCompletionRequiresCoverageAndEnding() {
        val first = MalPlaybackEvidence(100_000).record(0, 45_000)
        val second = MalPlaybackEvidence(100_000).record(45_000, 95_000)
        assertFalse(first.qualifiesForCompletion(85))
        assertFalse(second.qualifiesForCompletion(85))
        assertTrue(first.merge(second).qualifiesForCompletion(95))
        assertFalse(MalPlaybackEvidence(100_000).record(0, 85_000).qualifiesForCompletion(85))
        assertFalse(first.merge(MalPlaybackEvidence(120_000).record(90_000, 120_000)).qualifiesForCompletion(80))
        assertTrue(MalPlaybackEvidence(100_000).record(0, 40_000).record(50_000, 95_000).qualifiesForCompletion(85))
    }

    @Test fun terminalCreditsCanBeSkippedWithoutCountingUnwatchedContent() {
        val watched = MalPlaybackEvidence(100_000, terminalCreditsStartMs = 90_000).record(0, 89_500)
        assertTrue(watched.qualifiesForCompletion(85))
        assertFalse(watched.qualifiesForCompletion(95))
        assertFalse(MalPlaybackEvidence(100_000, terminalCreditsStartMs = 90_000)
            .record(88_000, 95_000).qualifiesForCompletion(85))
        assertFalse(MalPlaybackEvidence(100_000, terminalCreditsStartMs = 60_000)
            .record(0, 85_000).qualifiesForCompletion(85))
    }

    @Test fun speedAndEndOfPlaybackAreHandledWithoutCountingLargeJumps() {
        val tracker = MalPlaybackEvidenceTracker()
        tracker.observe(MalPlaybackSample(0, 100_000, true, speed = 2f), 0)
        tracker.observe(MalPlaybackSample(2_000, 100_000, true, speed = 2f), 1_000)
        tracker.observe(MalPlaybackSample(98_000, 100_000, true), 2_000)
        tracker.observe(MalPlaybackSample(100_000, 100_000, false, ended = true), 4_000)
        assertEquals(4_000L, tracker.evidence.watchedMs)
        assertFalse(tracker.evidence.qualifiesForCompletion(80))
    }
}
