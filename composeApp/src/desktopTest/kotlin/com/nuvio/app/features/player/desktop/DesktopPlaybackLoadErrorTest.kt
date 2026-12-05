package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopPlaybackLoadErrorTest {
    private val source = "https://example.invalid/video"
    private val headers = mapOf("user-agent" to "Mozilla/5.0", "Referer" to "https://example.invalid/")

    @Test
    fun retriesOnlyBrowserAgentRejectionsOnce() {
        val fallback = headers + ("user-agent" to "StarlitPlayer/1.0")
        assertEquals(fallback, rejectedUserAgentRetryHeaders(source, headers, 403, false))
        assertEquals(fallback, rejectedUserAgentRetryHeaders(source, headers, 428, false))
        assertNull(rejectedUserAgentRetryHeaders(source, headers, 403, true))
        assertNull(rejectedUserAgentRetryHeaders(source, headers, 404, false))
        assertNull(rejectedUserAgentRetryHeaders(source, emptyMap(), 403, false))
        assertNull(rejectedUserAgentRetryHeaders(source, fallback, 403, false))
        assertNull(rejectedUserAgentRetryHeaders("http://127.0.0.1:1234/video", headers, 403, false))
        assertNull(rejectedUserAgentRetryHeaders("file:///video.mkv", headers, 403, false))
    }

    @Test
    fun exposesOnlyTechnicalCodesWithoutRawSourceInformation() {
        assertEquals("HTTP 403", desktopPlaybackErrorDetail(-13, 403))
        assertEquals("MPV_ERROR_UNKNOWN_FORMAT", desktopPlaybackErrorDetail(-17, null))
        assertNull(desktopPlaybackErrorDetail(-13, null))
    }
}
