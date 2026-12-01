package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.player.skip.AutoSkipSegmentType
import com.nuvio.app.features.player.skip.DownloadedSkipRequest
import com.nuvio.app.features.player.skip.SkipInterval
import com.nuvio.app.features.player.skip.detectDownloadedSkipIntervals
import com.nuvio.app.features.player.skip.isLocalFingerprint
import com.nuvio.app.features.player.skip.resolvePlaybackSkipIntervals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class FingerprintPlaybackBinding(
    val key: PlaybackKey,
    val profile: Int,
    val source: String,
    val audioOrdinal: Int,
    val durationMs: Long,
    val userId: String,
    val anonymous: Boolean,
    val serverUrl: String,
    val profileIdentity: String,
    val torrentHash: String?,
)

internal fun PlayerScreenRuntime.currentSkipSourceUrl(): String? =
    if (activeTorrentInfoHash != null) p2pResolvedSourceUrl else activeSourceUrl

internal fun PlayerScreenRuntime.currentFingerprintBinding(): FingerprintPlaybackBinding? {
    val account = AuthRepository.state.value as? AuthState.Authenticated ?: return null
    val profile = ProfileRepository.state.value.activeProfile ?: return null
    if (profile.profileIndex != profileId) return null
    return currentSkipSourceUrl()?.takeIf { !privatePlayback && isSeries && selectedAudioIndex >= 0 &&
        activeSourceAudioUrl.isNullOrBlank() && playerSettingsUiState.skipIntroEnabled &&
        playbackSnapshotKey == activePlaybackKey && playerControllerSourceUrl == it &&
        playbackSnapshot.durationMs >= 600_000
    }?.let { FingerprintPlaybackBinding(activePlaybackKey, profileId, it, selectedAudioIndex,
        playbackSnapshot.durationMs, account.userId, account.isAnonymous, ServerConfigurationRepository.active.value.backendUrl,
        "${profile.id}:${profile.createdAt}", activeTorrentInfoHash) }
}

internal fun PlayerScreenRuntime.validFingerprintIntervals(): List<SkipInterval> {
    val current = currentFingerprintBinding() ?: return emptyList()
    return localFingerprintIntervals.takeIf { localFingerprintBinding == current }.orEmpty()
}

@Composable
internal fun PlayerScreenRuntime.BindLocalFingerprintEffects() {
    val auth by AuthRepository.state.collectAsState()
    val server by ServerConfigurationRepository.active.collectAsState()
    val profile by ProfileRepository.state.collectAsState()
    LaunchedEffect(activePlaybackKey, activeSourceUrl, p2pResolvedSourceUrl, activeSourceAudioUrl,
        activeSourceHeaders, auth, server.backendUrl, profile.activeProfile?.id, profileId, privatePlayback,
        selectedAudioIndex, skipLookupComplete, playerSettingsUiState.skipIntroEnabled) {
        localFingerprintBinding = null
        localFingerprintIntervals = emptyList()
        if (privatePlayback || !isSeries || !skipLookupComplete || !playerSettingsUiState.skipIntroEnabled) return@LaunchedEffect
        val season = activeSeasonNumber ?: return@LaunchedEffect
        val episode = activeEpisodeNumber ?: return@LaunchedEffect
        val binding = withTimeoutOrNull(30_000) {
            snapshotFlow {
                currentFingerprintBinding()?.takeIf {
                    !playbackSnapshot.isLoading && (it.source.startsWith("file:") ||
                        playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs >= 30_000L)
                }
            }.first { it != null }
        } ?: return@LaunchedEffect
        val existing = resolvePlaybackSkipIntervals(
            providerSkipIntervals, playerController?.getPlaybackChapters().orEmpty(), binding.durationMs, isMovie = false,
        ).filterNot { it.isLocalFingerprint() }
        val wanted = setOf(AutoSkipSegmentType.INTRO, AutoSkipSegmentType.OUTRO) -
            existing.mapNotNull { AutoSkipSegmentType.fromSkipIntervalType(it.type) }.toSet()
        val request = DownloadedSkipRequest(binding.profile, parentMetaId, season, episode, binding.source,
            binding.durationMs, wanted, binding.audioOrdinal, existing,
            sanitizePlaybackHeaders(activeSourceHeaders), binding.torrentHash)
        val detected = coroutineScope {
            val scan = async { detectDownloadedSkipIntervals(request) }
            val monitor = launch {
                snapshotFlow {
                    currentFingerprintBinding() != binding ||
                        (!binding.source.startsWith("file:") && (playbackSnapshot.isLoading ||
                            playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs < 8_000L))
                }.first { it }
                scan.cancel()
            }
            try { scan.await() } finally { monitor.cancel() }
        }
        if (binding != currentFingerprintBinding()) return@LaunchedEffect
        localFingerprintBinding = binding
        localFingerprintIntervals = detected
    }
}
