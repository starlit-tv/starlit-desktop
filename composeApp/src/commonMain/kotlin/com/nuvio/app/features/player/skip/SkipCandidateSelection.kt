package com.nuvio.app.features.player.skip

internal fun skipCategory(interval: SkipInterval): String? =
    AutoSkipSegmentType.fromSkipIntervalType(interval.type)?.storedValue
        ?: interval.type.takeIf { it == "post-credits" }

/** Preserve every candidate until the active file can validate its duration. */
internal fun prioritizeEpisodeCandidates(
    title: List<SkipInterval>,
    animeSkip: List<SkipInterval>,
    aniSkip: List<SkipInterval>,
): List<SkipInterval> {
    val (fallback, primary) = title.partition { it.provider == "theintrodb" }
    val ordinary = primary + animeSkip + aniSkip + fallback
    val animeOpening = animeSkip + aniSkip + primary + fallback
    return ordinary.mapNotNull(::skipCategory).distinct().flatMap { category ->
        val ordered = if (category == "intro") animeOpening else ordinary
        ordered.filter { skipCategory(it) == category && it.hasValidSeekTimes() }
    }.distinct()
}

internal fun List<SkipInterval>.selectPreferredSkipIntervals(): List<SkipInterval> =
    filter { it.hasValidSeekTimes() && skipCategory(it) != null }
        .distinctBy(::skipCategory).protectPostCredits()

/** A provider may describe several non-overlapping portions of the same category. */
internal fun selectValidatedSkipIntervals(candidates: List<SkipInterval>): List<SkipInterval> =
    candidates.filter { skipCategory(it) != null }.groupBy(::skipCategory).values.flatMap { group ->
        val preferred = group.first()
        if (preferred.provider == "aniskip") return@flatMap listOf(preferred)
        group.filter { it.provider == preferred.provider }
            .fold(mutableListOf<SkipInterval>()) { selected, interval ->
                if (selected.none { it.startTime < interval.endTime && interval.startTime < it.endTime }) {
                    selected.add(interval)
                }
                selected
            }
    }
