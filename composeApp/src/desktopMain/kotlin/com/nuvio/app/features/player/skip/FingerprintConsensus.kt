package com.nuvio.app.features.player.skip

import kotlin.math.abs

internal object FingerprintConsensus {
    private const val AGREEMENT_SECONDS = 3.0
    private const val MATCH_EDGE_GUARD = 1.5

    private data class Candidate(val start: Double, val end: Double, val anchored: Boolean)

    /**
     * Independent episode references must agree. Auto-skip additionally requires
     * two trusted chapter/provider anchors, a dense match, and interior margins.
     * A learned marker can never become an anchor for another episode.
     */
    fun resolve(current: FingerprintWindow, references: List<FingerprintWindow>): SkipInterval? {
        if (!current.valid()) return null
        val candidates = references.asSequence().filter {
            it.valid() && it.key.scope == current.key.scope && it.key.series == current.key.series &&
                it.key.tail == current.key.tail && it.key.audioOrdinal == current.key.audioOrdinal &&
                it.key.episode != current.key.episode && it.key.source != current.key.source &&
                abs(it.key.episode - current.key.episode) <= 3
        }.distinctBy { it.key.episode }.distinctBy { it.key.source }.take(4)
            .mapNotNull { candidate(current, it) }.toList()
        val first = candidates.firstOrNull() ?: return null
        if (candidates.any {
                abs(it.start - first.start) > AGREEMENT_SECONDS || abs(it.end - first.end) > AGREEMENT_SECONDS
            }) return null
        val start = candidates.maxOf { it.start } + MATCH_EDGE_GUARD
        val end = candidates.minOf { it.end } - MATCH_EDGE_GUARD
        if (end - start < 15.0 || start < current.offset || end > current.durationMs / 1000.0) return null
        val provider = if (candidates.count { it.anchored } >= 2) {
            LOCAL_FINGERPRINT_CONFIRMED_PROVIDER
        } else LOCAL_FINGERPRINT_PROVIDER
        return SkipInterval(start, end, if (current.key.tail) "outro" else "intro", provider)
    }

    private fun candidate(current: FingerprintWindow, reference: FingerprintWindow): Candidate? {
        val max = if (current.key.tail) 150.0 else 120.0
        val match = ChromaprintMatcher.match(current.points, reference.points, max) ?: return null
        val start = current.offset + match.start
        val end = current.offset + match.end
        val referenceStart = reference.offset + match.referenceStart
        val referenceEnd = reference.offset + match.referenceEnd
        val anchor = reference.anchor
        val anchored = anchor != null && match.density >= 0.95 &&
            abs(referenceStart - anchor.start) <= 4.0 && abs(referenceEnd - anchor.end) <= 4.0
        // Do not skip outside an anchored reference's known interval.
        val safeStart = if (anchored) maxOf(start, start + anchor.start - referenceStart) else start
        val safeEnd = if (anchored) minOf(end, end + anchor.end - referenceEnd) else end
        return Candidate(safeStart, safeEnd, anchored)
    }
}
