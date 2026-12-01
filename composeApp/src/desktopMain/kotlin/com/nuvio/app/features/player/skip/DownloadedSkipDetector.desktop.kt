package com.nuvio.app.features.player.skip

import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsRepository
import java.io.File
import java.net.URI
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val detectorLock = Mutex()
private val supportedExtensions = setOf("mkv", "mp4", "webm", "m4v", "mov", "avi", "ts", "mpg", "mpeg", "flv", "ogv")

internal actual suspend fun detectDownloadedSkipIntervals(request: DownloadedSkipRequest): List<SkipInterval> =
    withContext(Dispatchers.IO) {
        if (!detectorLock.tryLock()) return@withContext emptyList()
        try {
            detect(request)
        } finally {
            detectorLock.unlock()
        }
    }

internal actual fun clearLocalFingerprintProfile(profileId: Int) {
    DesktopFingerprintScope.deleteProfile(profileId)
}

internal actual fun invalidateLocalFingerprintSession() = DesktopFingerprintScope.invalidate()

private suspend fun detect(request: DownloadedSkipRequest): List<SkipInterval> {
    if (request.durationMs < 600_000 || request.audioOrdinal !in 0..31) return emptyList()
    val session = DesktopFingerprintScope.open(request.profileId) ?: return emptyList()
    val ffmpeg = FfmpegChromaprint.installed() ?: return emptyList()
    DownloadsRepository.ensureLoaded()
    val queue = DownloadsRepository.uiState.value
    if (queue.profileId != request.profileId) return emptyList()
    val eligible = queue.items.filter { item ->
        item.isPlayable && item.parentMetaId == request.parentMetaId &&
            item.seasonNumber == request.season && item.episodeNumber != null
    }
    val source = request.sourceUri.localMediaFile()
    if (source == null) return detectStream(request, session, ffmpeg, eligible)
    val current = eligible.firstOrNull {
        it.episodeNumber == request.episode && it.localFileUri?.localMediaFile() == source
    } ?: return emptyList()
    if (verifiedFile(current, session) != source) return emptyList()
    val sourceKey = source.identity()
    val series = fingerprintDigest("series-v1", request.parentMetaId, request.season.toString())
    val duration = ffmpeg.duration(source)?.let { (it * 1000).toLong() } ?: return emptyList()
    if (abs(duration - request.durationMs) > 2_000) return emptyList()
    val result = mutableListOf<SkipInterval>()
    for (tail in listOf(false, true)) {
        currentCoroutineContext().ensureActive()
        if (!session.current() || source.identity() != sourceKey) return emptyList()
        withTimeoutOrNull(35_000) {
            val key = FingerprintKey(session.scope, series, request.episode, sourceKey, request.audioOrdinal, tail)
            val anchor = trustedAnchor(request, tail)
            val window = obtainWindow(ffmpeg, session, key, source, duration, anchor) ?: return@withTimeoutOrNull
            val type = if (tail) AutoSkipSegmentType.OUTRO else AutoSkipSegmentType.INTRO
            if (type !in request.wanted) return@withTimeoutOrNull
            val references = DesktopFingerprintScope.neighbors(session, key).toMutableList()
            addDownloadedReferences(ffmpeg, session, key, eligible, source, references)
            resolveWithImportedReferences(window, references, DesktopFingerprintScope.importedNeighbors(session, key))
                ?.let(result::add)
        }
    }
    return result.takeIf { session.current() && source.identity() == sourceKey }.orEmpty()
}

private fun trustedAnchor(request: DownloadedSkipRequest, tail: Boolean): ChromaprintMatcher.Match? {
    val type = if (tail) AutoSkipSegmentType.OUTRO else AutoSkipSegmentType.INTRO
    return request.trusted.filter { !it.isLocalFingerprint() && it.hasValidSeekTimes() &&
        AutoSkipSegmentType.fromSkipIntervalType(it.type) == type
    }.singleOrNull()?.let { ChromaprintMatcher.Match(it.startTime, it.endTime) }
}

private suspend fun addDownloadedReferences(
    ffmpeg: FfmpegChromaprint,
    session: DesktopFingerprintScope.Session,
    key: FingerprintKey,
    eligible: List<DownloadItem>,
    source: File?,
    references: MutableList<FingerprintWindow>,
) {
    val existingEpisodes = references.mapTo(mutableSetOf()) { it.key.episode }
    val neighbors = eligible.asSequence()
        .filter { it.episodeNumber != key.episode && abs(it.episodeNumber!! - key.episode) <= 3 }
        .sortedBy { abs(it.episodeNumber!! - key.episode) }.distinctBy { it.episodeNumber }
        .filter { it.episodeNumber !in existingEpisodes }
        .take((2 - references.size).coerceAtLeast(0))
    for (item in neighbors) {
        currentCoroutineContext().ensureActive()
        if (!session.current()) return
        val file = verifiedFile(item, session)?.takeIf { it != source } ?: continue
        val duration = ffmpeg.duration(file)?.let { (it * 1000).toLong() } ?: continue
        val referenceKey = key.copy(episode = item.episodeNumber!!, source = file.identity())
        obtainWindow(ffmpeg, session, referenceKey, file, duration, null)?.let(references::add)
    }
}

private suspend fun obtainWindow(
    ffmpeg: FfmpegChromaprint,
    session: DesktopFingerprintScope.Session,
    key: FingerprintKey,
    source: File,
    durationMs: Long,
    anchor: ChromaprintMatcher.Match?,
): FingerprintWindow? {
    if (!session.current()) return null
    DesktopFingerprintScope.exact(session, key, durationMs)?.let { cached ->
        val updated = cached.copy(anchor = anchor ?: cached.anchor)
        if (updated.valid() && updated.anchor != cached.anchor) DesktopFingerprintScope.remember(session, updated)
        return updated.takeIf(FingerprintWindow::valid) ?: cached
    }
    val offset = if (key.tail) durationMs / 1000.0 - FfmpegChromaprint.ENDING_SECONDS else 0.0
    val seconds = if (key.tail) FfmpegChromaprint.ENDING_SECONDS else FfmpegChromaprint.OPENING_SECONDS
    val points = ffmpeg.fingerprint(source, offset, seconds, key.audioOrdinal) ?: return null
    if (!session.current() || source.identity() != key.source) return null
    val safeAnchor = anchor?.takeIf { it.start >= offset && it.end <= offset + seconds }
    val window = FingerprintWindow(key, durationMs, offset, points, System.currentTimeMillis(), safeAnchor)
    if (!window.valid()) return null
    DesktopFingerprintScope.remember(session, window)
    return window
}

private suspend fun detectStream(
    request: DownloadedSkipRequest,
    session: DesktopFingerprintScope.Session,
    ffmpeg: FfmpegChromaprint,
    eligible: List<DownloadItem>,
): List<SkipInterval> {
    val source = try {
        if (request.torrentHash != null) {
            CachedTorrentFingerprintSource.open(request.sourceUri, request.torrentHash)
        } else {
            DirectFingerprintRangeSource.open(request.sourceUri, request.sourceHeaders)
        }
    } catch (_: java.io.IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } ?: return emptyList()
    try {
        return FingerprintRangeRelay(source).use { relay ->
            scanRelay(request, session, ffmpeg, eligible, relay)
        }
    } catch (_: java.io.IOException) {
        return emptyList()
    } finally {
        source.close()
    }
}

private suspend fun scanRelay(
    request: DownloadedSkipRequest,
    session: DesktopFingerprintScope.Session,
    ffmpeg: FfmpegChromaprint,
    eligible: List<DownloadItem>,
    relay: FingerprintRangeRelay,
): List<SkipInterval> {
    val duration = ffmpeg.duration(relay)?.let { (it * 1000).toLong() } ?: return emptyList()
    if (abs(duration - request.durationMs) > 2_000) return emptyList()
    val series = fingerprintDigest("series-v1", request.parentMetaId, request.season.toString())
    val results = mutableListOf<SkipInterval>()
    for (tail in listOf(false, true)) {
        currentCoroutineContext().ensureActive()
        if (!session.current()) return emptyList()
        withTimeoutOrNull(35_000) {
            val key = FingerprintKey(session.scope, series, request.episode, relay.identity, request.audioOrdinal, tail)
            val window = obtainRelayWindow(ffmpeg, session, key, relay, duration, trustedAnchor(request, tail))
                ?: return@withTimeoutOrNull
            val type = if (tail) AutoSkipSegmentType.OUTRO else AutoSkipSegmentType.INTRO
            if (type !in request.wanted) return@withTimeoutOrNull
            val references = DesktopFingerprintScope.neighbors(session, key).toMutableList()
            addDownloadedReferences(ffmpeg, session, key, eligible, null, references)
            resolveWithImportedReferences(window, references, DesktopFingerprintScope.importedNeighbors(session, key))
                ?.copy(provider = LOCAL_FINGERPRINT_PROVIDER)?.let(results::add)
        }
    }
    return results.takeIf { session.current() }.orEmpty()
}

private suspend fun obtainRelayWindow(
    ffmpeg: FfmpegChromaprint,
    session: DesktopFingerprintScope.Session,
    key: FingerprintKey,
    relay: FingerprintRangeRelay,
    durationMs: Long,
    anchor: ChromaprintMatcher.Match?,
): FingerprintWindow? {
    DesktopFingerprintScope.exact(session, key, durationMs)?.let { return it }
    val base = if (key.tail) durationMs / 1000.0 - FfmpegChromaprint.ENDING_SECONDS else 0.0
    val limit = base + if (key.tail) FfmpegChromaprint.ENDING_SECONDS else FfmpegChromaprint.OPENING_SECONDS
    val known = anchor?.takeIf { it.start >= base && it.end <= limit }
    val offset = known?.let { maxOf(base, it.start - 6.0) } ?: base
    val end = known?.let { minOf(limit, it.end + 6.0) } ?: limit
    val seconds = (end - offset).toInt().coerceAtLeast(1)
    val points = ffmpeg.fingerprint(relay, offset, seconds, key.audioOrdinal) ?: return null
    // A truncated cache window is not a complete fingerprint.
    if (points.size * ChromaprintMatcher.POINT_SECONDS < seconds - 4.0 || !session.current()) return null
    val window = FingerprintWindow(key, durationMs, offset, points, System.currentTimeMillis())
    if (!window.valid()) return null
    DesktopFingerprintScope.remember(session, window)
    return window
}

private fun verifiedFile(item: DownloadItem, session: DesktopFingerprintScope.Session): File? {
    if (!session.current() || DownloadsRepository.uiState.value.profileId != session.profileId) return null
    return DownloadsRepository.playableLocalFileUri(item)?.localMediaFile()
}

private fun File.identity(): String = fingerprintDigest(
    "local-file-v2", path, length().toString(), lastModified().toString(),
)

private fun String.localMediaFile(): File? = try {
    val uri = URI(this)
    if (uri.scheme != "file" || uri.authority != null) null else {
        File(uri).canonicalFile.takeIf {
            it.isFile && it.length() > 0 && it.extension.lowercase() in supportedExtensions
        }
    }
} catch (_: java.io.IOException) {
    null
} catch (_: IllegalArgumentException) {
    null
} catch (_: java.net.URISyntaxException) {
    null
}
