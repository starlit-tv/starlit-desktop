package com.nuvio.app.features.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopP2pSeekWatchdogTest {
    @Test fun fluctuatingBufferCannotExtendAStalledSeekIndefinitely() {
        var now = 0L
        val watchdog = DesktopP2pSeekWatchdog { now }
        watchdog.start("route", 42_000L)
        for (sample in 0..12) {
            now = sample * 1_000L
            watchdog.observe("route", buffering = true, paused = false,
                bufferedAheadMs = if (sample % 2 == 0) 500L else 200L)
            if (sample < 12) assertNull(watchdog.takeStalledPosition("route"))
        }
        assertNull(watchdog.takeStalledPosition("previous"))
        assertEquals(42_000L, watchdog.takeStalledPosition("route"))
        assertNull(watchdog.takeStalledPosition("route"))
    }

    @Test fun newProgressBeforeRecoveryAndNewSeekBothResetTheDeadline() {
        var now = 0L
        val watchdog = DesktopP2pSeekWatchdog { now }
        watchdog.start("route", 42_000L)
        watchdog.observe("route", true, false, 500L)
        now = 12_000L
        watchdog.observe("route", true, false, 200L)
        watchdog.observe("route", true, false, 550L)
        assertNull(watchdog.takeStalledPosition("route"))
        watchdog.start("route", 24_000L)
        now += 11_000L
        watchdog.observe("route", true, false, 100L)
        now += 2_000L
        watchdog.observe("route", true, false, 100L)
        assertNull(watchdog.takeStalledPosition("route"))
    }
}
