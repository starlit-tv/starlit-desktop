package com.nuvio.app.features.p2p

import java.util.concurrent.TimeUnit

/** Watches a single player seek until playback resumes or buffering stops making progress. */
internal class DesktopP2pSeekWatchdog(
    private val nowMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
) {
    private data class Seek(
        val url: String,
        val positionMs: Long,
        val requestedAtMs: Long,
        var lastProgressAtMs: Long = requestedAtMs,
        var bestBufferedAheadMs: Long = 0L,
        var stalled: Boolean = false,
    )

    private var seek: Seek? = null

    fun start(url: String, positionMs: Long) {
        seek = Seek(url, positionMs, nowMs())
    }

    fun observe(url: String, buffering: Boolean, paused: Boolean, bufferedAheadMs: Long) {
        val current = seek?.takeIf { it.url == url } ?: return
        val now = nowMs()
        if (paused || (!buffering && now - current.requestedAtMs >= SEEK_SETTLE_MS)) {
            seek = null
            return
        }
        if (!buffering) return
        // A fluctuating estimate can repeatedly regain the same bytes without
        // ever filling the buffer. Only new progress extends this seek's deadline.
        if (bufferedAheadMs > current.bestBufferedAheadMs) {
            current.lastProgressAtMs = now
            current.bestBufferedAheadMs = bufferedAheadMs
        }
        current.stalled = now - current.lastProgressAtMs >= STALL_TIMEOUT_MS
    }

    fun takeStalledPosition(url: String): Long? {
        val stalled = seek?.takeIf { it.url == url && it.stalled } ?: return null
        seek = null
        return stalled.positionMs
    }

    fun clear() { seek = null }

    private companion object {
        const val SEEK_SETTLE_MS = 1_000L
        const val STALL_TIMEOUT_MS = 12_000L
    }
}
