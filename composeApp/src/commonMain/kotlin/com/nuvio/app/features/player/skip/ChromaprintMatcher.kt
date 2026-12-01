// SPDX-FileCopyrightText: 2022 ConfusedPolarBear
// SPDX-FileCopyrightText: 2024-2026 rlauuzo
// SPDX-FileCopyrightText: 2024-2026 AbandonedCart
// SPDX-FileCopyrightText: 2024-2026 Kilian von Pflugk
// SPDX-FileCopyrightText: 2026 mani
// SPDX-License-Identifier: GPL-3.0-only
package com.nuvio.app.features.player.skip

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Bounded adaptation of Intro Skipper's ChromaprintAnalyzer (GPL-3.0-only):
 * https://github.com/intro-skipper/intro-skipper/blob/a6e8fbadae11bb873f00dfca5c467195186b1942/IntroSkipper/Analyzers/ChromaprintAnalyzer.cs
 * Vote for relative offsets, then find dense runs of similar 32-bit points.
 * More conservative than library-wide analysis: uncertain matches are omitted.
 */
internal object ChromaprintMatcher {
    // Chromaprint hop: 1365 samples at 11025 Hz (see upstream ChromaprintConstants).
    const val POINT_SECONDS = 1365.0 / 11025.0
    const val MAX_POINTS = 3_000
    private const val MIN_MATCH_SECONDS = 15.0
    private const val MAX_POINT_DIFFERENCES = 6
    private const val MAX_GAP_POINTS = 6
    private const val MIN_SEED_VOTES = 6
    private const val MAX_SHIFTS = 24
    private const val MIN_DENSITY = 0.85

    internal data class Match(
        val start: Double,
        val end: Double,
        val referenceStart: Double = start,
        val referenceEnd: Double = end,
        val density: Double = 1.0,
    )
    private data class Run(val start: Int, val last: Int, val matches: Int, val shift: Int) {
        val length: Int get() = last - start + 1
        val seconds: Double get() = length * POINT_SECONDS
    }

    fun match(left: IntArray, right: IntArray, maximumSeconds: Double): Match? {
        if (left.size !in 1..MAX_POINTS || right.size !in 1..MAX_POINTS) return null
        val candidates = candidateShifts(left, right).mapNotNull { shift ->
            bestRun(left, right, shift)
        }.sortedByDescending { it.length }
        val best = candidates.firstOrNull() ?: return null
        // Identical episodes, long shared scenes, and equally plausible alternative
        // positions are not safe segment predictions.
        if (best.seconds !in MIN_MATCH_SECONDS..maximumSeconds) return null
        if (candidates.drop(1).any {
                it.length >= best.length * 0.9 && abs(it.start - best.start) * POINT_SECONDS > 5.0
            }) return null
        return Match(
            best.start * POINT_SECONDS, (best.last + 1) * POINT_SECONDS,
            (best.start + best.shift) * POINT_SECONDS, (best.last + 1 + best.shift) * POINT_SECONDS,
            best.matches.toDouble() / best.length,
        )
    }

    private fun candidateShifts(left: IntArray, right: IntArray): List<Int> {
        val leftIndex = uniquePoints(left)
        val rightIndex = uniquePoints(right)
        val votes = mutableMapOf<Int, Int>()
        for ((point, position) in leftIndex) {
            for (delta in -2..2) {
                val referencePosition = rightIndex[point + delta] ?: continue
                val shift = referencePosition - position
                votes[shift] = (votes[shift] ?: 0) + 1
            }
        }
        return votes.entries.asSequence()
            .filter { it.value >= MIN_SEED_VOTES }
            .sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { abs(it.key) })
            .take(MAX_SHIFTS).map { it.key }.toList()
    }

    // Repeated low-information points must not manufacture alignment votes.
    private fun uniquePoints(points: IntArray): Map<Int, Int> {
        val index = HashMap<Int, Int>()
        val duplicates = HashSet<Int>()
        points.forEachIndexed { position, point ->
            if (index.put(point, position) != null) duplicates.add(point)
        }
        duplicates.forEach(index::remove)
        return index
    }

    private fun bestRun(left: IntArray, right: IntArray, shift: Int): Run? {
        var current: Run? = null
        var best: Run? = null
        fun consider(run: Run?) {
            if (run == null || run.seconds < MIN_MATCH_SECONDS ||
                run.matches.toDouble() / run.length < MIN_DENSITY) return
            val distinctPoints = (run.start..run.last).mapTo(HashSet()) { left[it] }.size
            if (distinctPoints < min(64, run.length / 4)) return
            if (best == null || run.length > best!!.length) best = run
        }
        for (i in max(0, -shift) until min(left.size, right.size - shift)) {
            if ((left[i] xor right[i + shift]).countOneBits() > MAX_POINT_DIFFERENCES) continue
            val previous = current
            if (previous != null && i - previous.last <= MAX_GAP_POINTS) {
                current = Run(previous.start, i, previous.matches + 1, shift)
            } else {
                consider(previous)
                current = Run(i, i, 1, shift)
            }
        }
        consider(current)
        return best
    }
}
