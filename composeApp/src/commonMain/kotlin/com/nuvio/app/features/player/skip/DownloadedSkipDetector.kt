package com.nuvio.app.features.player.skip

internal const val LOCAL_FINGERPRINT_PROVIDER = "local-chromaprint"
internal const val LOCAL_FINGERPRINT_CONFIRMED_PROVIDER = "local-chromaprint-confirmed"

internal fun SkipInterval.isLocalFingerprint(): Boolean =
    provider == LOCAL_FINGERPRINT_PROVIDER || provider == LOCAL_FINGERPRINT_CONFIRMED_PROVIDER

internal data class DownloadedSkipRequest(
    val profileId: Int,
    val parentMetaId: String,
    val season: Int,
    val episode: Int,
    val sourceUri: String,
    val durationMs: Long,
    val wanted: Set<AutoSkipSegmentType>,
    val audioOrdinal: Int,
    val trusted: List<SkipInterval>,
    val sourceHeaders: Map<String, String> = emptyMap(),
    val torrentHash: String? = null,
)

internal expect suspend fun detectDownloadedSkipIntervals(request: DownloadedSkipRequest): List<SkipInterval>
internal expect fun clearLocalFingerprintProfile(profileId: Int)
internal expect fun invalidateLocalFingerprintSession()
