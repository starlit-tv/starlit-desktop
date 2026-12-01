package com.nuvio.app.features.player.skip

internal const val LOCAL_FINGERPRINT_PROVIDER = "local-chromaprint"

internal data class DownloadedSkipRequest(
    val profileId: Int,
    val parentMetaId: String,
    val season: Int,
    val episode: Int,
    val sourceUri: String,
    val durationMs: Long,
    val wanted: Set<AutoSkipSegmentType>,
)

internal expect suspend fun detectDownloadedSkipIntervals(request: DownloadedSkipRequest): List<SkipInterval>
