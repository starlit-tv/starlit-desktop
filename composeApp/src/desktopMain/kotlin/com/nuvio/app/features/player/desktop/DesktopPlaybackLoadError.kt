package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.sanitizePlaybackHeaders
import com.nuvio.app.features.player.desktop.hls.isDefaultAllowedHlsTarget
import java.net.URI

/**
 * Retry a rejected browser User-Agent at most once for an HTTP source.
 * The retry preserves sanitized headers and the normal HLS proxy policy.
 * Do not change the default agent or cache a decision across unrelated sources.
 */
internal fun rejectedUserAgentRetryHeaders(
    sourceUrl: String,
    headers: Map<String, String>,
    httpStatus: Int?,
    alreadyRetried: Boolean,
): Map<String, String>? {
    if (alreadyRetried || httpStatus !in setOf(403, 428)) return null
    val uri = runCatching { URI(sourceUrl) }.getOrNull() ?: return null
    if (uri.scheme !in listOf("http", "https") || !isDefaultAllowedHlsTarget(uri)) return null
    val sanitized = sanitizePlaybackHeaders(headers)
    val userAgents = sanitized.entries.filter { it.key.equals("User-Agent", ignoreCase = true) }
    val agent = userAgents.singleOrNull() ?: return null
    if (!agent.value.startsWith("Mozilla/", ignoreCase = true)) return null
    return sanitized + (agent.key to "StarlitPlayer/1.0")
}

internal fun desktopPlaybackErrorDetail(mpvCode: Int, httpStatus: Int?): String? {
    if (httpStatus != null && httpStatus in 400..599) return "HTTP $httpStatus"
    return when (mpvCode) {
        -14 -> "MPV_ERROR_AO_INIT_FAILED"
        -15 -> "MPV_ERROR_VO_INIT_FAILED"
        -16 -> "MPV_ERROR_NOTHING_TO_PLAY"
        -17 -> "MPV_ERROR_UNKNOWN_FORMAT"
        -18 -> "MPV_ERROR_UNSUPPORTED"
        else -> null
    }
}
