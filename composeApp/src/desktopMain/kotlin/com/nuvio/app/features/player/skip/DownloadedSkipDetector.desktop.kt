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
            withTimeoutOrNull(60_000) { detect(request) }.orEmpty()
        } finally {
            detectorLock.unlock()
        }
    }

private suspend fun detect(request: DownloadedSkipRequest): List<SkipInterval> {
    // Require disjoint opening/ending windows. Never guess on shorts or unknown durations.
    if (request.durationMs < 600_000 || request.wanted.isEmpty()) return emptyList()
    val ffmpeg = FfmpegChromaprint.installed() ?: return emptyList()
    DownloadsRepository.ensureLoaded()
    val queue = DownloadsRepository.uiState.value
    if (queue.profileId != request.profileId) return emptyList()
    val source = request.sourceUri.localMediaFile() ?: return emptyList()
    val eligible = queue.items.filter { item ->
        item.isPlayable && item.parentMetaId == request.parentMetaId &&
            item.seasonNumber == request.season && item.episodeNumber != null
    }
    val current = eligible.firstOrNull {
        it.episodeNumber == request.episode && it.localFileUri?.localMediaFile() == source
    } ?: return emptyList()
    val references = eligible.asSequence()
        .filter { it.episodeNumber != current.episodeNumber }
        .sortedBy { abs(it.episodeNumber!! - request.episode) }
        .distinctBy { it.episodeNumber }
        .mapNotNull { verifiedFile(it, request.profileId) }
        .filter { it != source }.distinct().take(2).toList()
    if (references.isEmpty() || verifiedFile(current, request.profileId) != source) return emptyList()

    val result = mutableListOf<SkipInterval>()
    val sourceLength = source.length()
    val sourceModified = source.lastModified()
    for (type in listOf(AutoSkipSegmentType.INTRO, AutoSkipSegmentType.OUTRO)) {
        if (type !in request.wanted) continue
        if (DownloadsRepository.uiState.value.profileId != request.profileId) return emptyList()
        val tail = type == AutoSkipSegmentType.OUTRO
        val offset = if (tail) {
            val mediaDuration = ffmpeg.duration(source) ?: continue
            // Do not infer a tail offset from an unknown or mismatched playback clock.
            if (abs(mediaDuration - request.durationMs / 1000.0) > 2.0) continue
            mediaDuration - FfmpegChromaprint.ENDING_SECONDS
        } else 0.0
        val match = compare(ffmpeg, source, references, tail, offset, request.profileId) ?: continue
        val interval = SkipInterval(match.start + offset, match.end + offset, type.storedValue, LOCAL_FINGERPRINT_PROVIDER)
        if (interval.hasValidSeekTimes() && interval.endTime <= request.durationMs / 1000.0) result += interval
    }
    return result.takeIf {
        DownloadsRepository.uiState.value.profileId == request.profileId &&
            source.length() == sourceLength && source.lastModified() == sourceModified
    }.orEmpty()
}

private suspend fun compare(
    ffmpeg: FfmpegChromaprint,
    source: File,
    references: List<File>,
    tail: Boolean,
    sourceOffset: Double,
    profileId: Int,
): ChromaprintMatcher.Match? {
    val seconds = if (tail) FfmpegChromaprint.ENDING_SECONDS else FfmpegChromaprint.OPENING_SECONDS
    val fingerprint = ffmpeg.fingerprint(source, sourceOffset, seconds) ?: return null
    val matches = mutableListOf<ChromaprintMatcher.Match>()
    for (reference in references) {
        currentCoroutineContext().ensureActive()
        if (DownloadsRepository.uiState.value.profileId != profileId) return null
        val offset = if (tail) (ffmpeg.duration(reference) ?: continue) - seconds else 0.0
        val other = ffmpeg.fingerprint(reference, offset, seconds) ?: continue
        val maximum = if (tail) 150.0 else 120.0
        ChromaprintMatcher.match(fingerprint, other, maximum)?.let(matches::add)
    }
    val first = matches.firstOrNull() ?: return null
    // If two neighbors produce candidates, require their boundaries to agree.
    if (matches.any { abs(it.start - first.start) > 5 || abs(it.end - first.end) > 5 }) return null
    val start = matches.maxOf { it.start }
    val end = matches.minOf { it.end }
    return ChromaprintMatcher.Match(start, end).takeIf { end - start >= 15.0 }
}

private fun verifiedFile(item: DownloadItem, profileId: Int): File? {
    if (DownloadsRepository.uiState.value.profileId != profileId) return null
    return DownloadsRepository.playableLocalFileUri(item)?.localMediaFile()
}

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
