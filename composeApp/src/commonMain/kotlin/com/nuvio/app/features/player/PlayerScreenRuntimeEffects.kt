package com.nuvio.app.features.player

import com.nuvio.app.features.addons.AddonPlayerAction
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.diagnostics.UsageDiagnostics
import com.nuvio.app.core.diagnostics.UsageEvent
import com.nuvio.app.core.ui.NuvioToastController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.shuffle.EpisodeShuffleRepository
import com.nuvio.app.features.shuffle.ShuffleSurface
import com.nuvio.app.features.shuffle.watchedShuffleEpisodes
import com.nuvio.app.features.shuffle.shuffleEpisodeProgress
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.myanimelist.isLikelyMyAnimeListAnime
import com.nuvio.app.features.myanimelist.markMyAnimeListRewatchOnPlayback
import com.nuvio.app.features.myanimelist.myAnimeListPlaybackUpdateThresholdPercent
import com.nuvio.app.features.myanimelist.shouldUpdateMalAfterPlayback
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.p2p.P2pStreamingState
import com.nuvio.app.features.player.skip.AutoSkipSegmentType
import com.nuvio.app.features.player.skip.NextEpisodeInfo
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.player.skip.SkipIntroRepository
import com.nuvio.app.features.player.skip.SkipPlaybackLookup
import com.nuvio.app.features.player.skip.isLocalFingerprint
import com.nuvio.app.features.player.skip.resolvePlaybackSkipIntervals
import com.nuvio.app.features.player.skip.autoSkipKey
import com.nuvio.app.features.player.skip.autoSkipKeysCompletedBy
import com.nuvio.app.features.player.skip.shouldAutoSkip
import com.nuvio.app.features.player.skip.internalSkipAction
import com.nuvio.app.features.player.skip.intervalsAtSeekPositions
import com.nuvio.app.features.streams.BingeGroupCacheRepository
import com.nuvio.app.features.streams.StreamLinkCacheRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.hasLikelyExpiringPlaybackCredentials
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.isDesktop
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watching.application.WatchingState
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

@Composable
internal fun PlayerScreenRuntime.BindPlayerRuntimeEffects() {
    var playbackReadyReported by remember(activePlaybackKey) { mutableStateOf(false) }
    var playbackFailedReported by remember(activePlaybackKey) { mutableStateOf(false) }
    var torrentEngineFailureReported by remember(activePlaybackKey) { mutableStateOf(false) }
    LaunchedEffect(activePlaybackKey, playbackSnapshot.isPlaying) {
        if (!privatePlayback && playbackSnapshot.isPlaying && !playbackReadyReported) {
            playbackReadyReported = true
            UsageDiagnostics.track(UsageEvent.PlaybackReady)
        }
    }
    LaunchedEffect(activePlaybackKey, errorMessage) {
        if (!privatePlayback && errorMessage != null && !playbackFailedReported) {
            playbackFailedReported = true
            UsageDiagnostics.track(UsageEvent.PlaybackFailed)
        }
    }
    // Fixed slow-start warning, no URL, title, tracker, source or playback position.
    LaunchedEffect(activePlaybackKey, activeSourceUrl, activeTorrentInfoHash) {
        if (activeSourceUrl == null && activeTorrentInfoHash == null) return@LaunchedEffect
        delay(30_000)
        if (!privatePlayback && !playbackReadyReported && !playbackFailedReported && errorMessage == null) {
            UsageDiagnostics.track(UsageEvent.PlaybackStartupSlow)
        }
    }
    val currentFeedback = liveGestureFeedback ?: gestureFeedback
    LaunchedEffect(currentFeedback) {
        if (currentFeedback != null) {
            renderedGestureFeedback = currentFeedback
        }
    }

    LaunchedEffect(parentMetaType, parentMetaId) {
        playerMeta = MetaDetailsRepository.peek(parentMetaType, parentMetaId)
        playerMetaVideos = playerMeta?.videos.orEmpty()
        if (playerMetaVideos.isEmpty()) {
            MetaDetailsRepository.fetch(parentMetaType, parentMetaId)?.let { meta ->
                playerMeta = meta
                playerMetaVideos = meta.videos
            }
        }
    }

    LaunchedEffect(metaUiState.meta, parentMetaType, parentMetaId) {
        val currentMeta = metaUiState.meta ?: return@LaunchedEffect
        if (currentMeta.type == parentMetaType && currentMeta.id == parentMetaId) {
            playerMeta = currentMeta
            playerMetaVideos = currentMeta.videos
        }
    }

    // A brief playback, preloading, or changing a source must not alter the MAL list.
    // Key the coroutine by threshold eligibility, not the changing playback position:
    // otherwise Compose cancels the in-flight MAL request on every playback tick.
    val malRewatchAttempted = remember { mutableSetOf<String>() }
    val eligibleForMalUpdate = !privatePlayback && isDesktop &&
        playbackSnapshotKey == activePlaybackKey &&
        shouldUpdateMalAfterPlayback(
            positionMs = playbackSnapshot.positionMs,
            durationMs = playbackSnapshot.durationMs,
            isPlaying = playbackSnapshot.isPlaying,
            isLoading = playbackSnapshot.isLoading,
            thresholdPercent = myAnimeListPlaybackUpdateThresholdPercent(),
        )
    var malEpisodeStartObserved by remember(
        profileId, parentMetaType, parentMetaId, activeVideoId, activeSeasonNumber, activeEpisodeNumber,
    ) { mutableStateOf(false) }
    val malPlayingNearBeginning = !privatePlayback && isDesktop &&
        playbackSnapshotKey == activePlaybackKey &&
        playbackSnapshot.isPlaying && !playbackSnapshot.isLoading &&
        playbackSnapshot.durationMs > 0L &&
        playbackSnapshot.positionMs in 0L..(playbackSnapshot.durationMs / 5L)
    LaunchedEffect(profileId, parentMetaId, activeVideoId, activeSeasonNumber, activeEpisodeNumber, malPlayingNearBeginning) {
        if (malPlayingNearBeginning) malEpisodeStartObserved = true
    }
    // Starting a rewatch and completing an episode are distinct events. The latter must
    // not be inferred from the configurable 55-95% start threshold alone. A stream
    // resumed near its end must not count as another completed rewatch.
    val malCompletionReached = eligibleForMalUpdate && malEpisodeStartObserved &&
        shouldUpdateMalAfterPlayback(
            positionMs = playbackSnapshot.positionMs,
            durationMs = playbackSnapshot.durationMs,
            isPlaying = playbackSnapshot.isPlaying,
            isLoading = playbackSnapshot.isLoading,
            thresholdPercent = 95,
        )
    val malPlaybackPhase = when {
        malCompletionReached -> 2
        eligibleForMalUpdate && malEpisodeStartObserved -> 1
        else -> 0
    }
    LaunchedEffect(
        profileId, parentMetaType, parentMetaId, activePlaybackKey,
        playerMeta, malPlaybackPhase, activeSeasonNumber, activeEpisodeNumber,
    ) {
        val meta = playerMeta
        if (malPlaybackPhase == 0 ||
            meta == null || !isLikelyMyAnimeListAnime(meta)) return@LaunchedEffect
        val key = "$profileId:$parentMetaType:$parentMetaId:$activePlaybackKey:$malPlaybackPhase"
        if (key in malRewatchAttempted) return@LaunchedEffect
        try {
            if (markMyAnimeListRewatchOnPlayback(
                meta = meta,
                playbackProfileId = profileId,
                positionMs = playbackSnapshot.positionMs,
                durationMs = playbackSnapshot.durationMs,
                seasonNumber = activeSeasonNumber,
                episodeNumber = activeEpisodeNumber,
                completionReached = malPlaybackPhase == 2,
            )) malRewatchAttempted += key
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Playback must continue even if the connected tracking service is unavailable.
        }
    }

    LaunchedEffect(currentStreamBingeGroup, parentMetaId) {
        val bg = currentStreamBingeGroup
        if (!privatePlayback && bg != null && parentMetaId.isNotBlank()) {
            BingeGroupCacheRepository.save(parentMetaId, bg)
        }
    }

    LaunchedEffect(activePlaybackKey, activeSourceUrl, activeSourceAudioUrl, activeSourceHeaders, activeSourceResponseHeaders) {
        errorMessage = null
        playerController = null
        playerControllerSourceUrl = null
        playbackSnapshot = PlayerPlaybackSnapshot()
        playbackSnapshotKey = null
        cancelNextEpisodeAutoPlay()
        isScrubbingTimeline = false
        scrubbingPositionMs = null
        liveGestureFeedback = null
        renderedGestureFeedback = null
        lockedOverlayVisible = false
        credentialRefreshJob?.cancel()
        credentialRefreshJob = null
        credentialRefreshAttemptedSourceUrl = null
        initialLoadCompleted = false
        hasPlaybackStarted = false
        lastProgressPersistEpochMs = 0L
        previousIsPlaying = false
        pendingSeekScrobbleRestart = false
        seekProgressSyncJob?.cancel()
        seekProgressSyncJob = null
        accumulatedSeekResetJob?.cancel()
        accumulatedSeekResetJob = null
        accumulatedSeekState = null
        speedBoostRestoreSpeed = null
        preferredAudioSelectionApplied = false
        appliedAudioPreferences = null
        preferredSubtitleSelectionApplied = false
        isUserExplicitAudioSelection = false
        isUserExplicitSubtitleSelection = false
        hasScannedTextTracksOnce = false
        selectedSubtitleIndex = -1
        selectedAddonSubtitleId = null
        useCustomSubtitles = false
        showSourcesPanel = false
        showEpisodesPanel = false
        episodeStreamsPanelState = EpisodeStreamsPanelState()
        PlayerStreamsRepository.clearEpisodeStreams()
        SubtitleRepository.clear()
        autoFetchedAddonSubtitlesForKey = null
        WatchProgressRepository.ensureLoaded()
    }

    val p2pRequest = currentP2pStreamRequest()
    LaunchedEffect(
        p2pRequestGeneration,
        p2pRequest,
        p2pSettingsUiState.p2pEnabled,
    ) {
        p2pRecoveryInProgress = false
        if (p2pRequest == null) {
            p2pResolvedSourceUrl = null
            P2pStreamingEngine.stopStream()
            return@LaunchedEffect
        }
        if (!P2pSettingsRepository.isVisible || !p2pSettingsUiState.p2pEnabled) {
            p2pResolvedSourceUrl = null
            P2pStreamingEngine.stopStream()
            return@LaunchedEffect
        }

        p2pResolvedSourceUrl = null
        errorMessage = null
        playerController = null
        playerControllerSourceUrl = null
        playbackSnapshot = PlayerPlaybackSnapshot()
        initialLoadCompleted = false

        try {
            val localUrl = P2pStreamingEngine.startStream(p2pRequest)
            if (currentP2pStreamRequest() == p2pRequest) {
                activeSourceAudioUrl = null
                activeSourceHeaders = emptyMap()
                activeSourceResponseHeaders = emptyMap()
                p2pResolvedSourceUrl = localUrl
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (!torrentEngineFailureReported) {
                torrentEngineFailureReported = true
                if (!privatePlayback) UsageDiagnostics.track(UsageEvent.TorrentEngineFailed)
            }
            errorMessage = getString(
                Res.string.player_error_failed_start_torrent,
                error.message ?: genericUnknownLabel,
            )
            controlsVisible = !playerControlsLocked
            initialLoadCompleted = true
        }
    }

    LaunchedEffect(p2pStreamingState, activeTorrentInfoHash) {
        val state = p2pStreamingState
        applyP2pRecoveryState(state)
        if (activeTorrentInfoHash != null && state is P2pStreamingState.Error) {
            if (!torrentEngineFailureReported) {
                torrentEngineFailureReported = true
                if (!privatePlayback) UsageDiagnostics.track(UsageEvent.TorrentEngineFailed)
            }
            p2pRecoveryInProgress = false
            p2pResolvedSourceUrl = null
            playerController = null
            playerControllerSourceUrl = null
            playbackSnapshot = PlayerPlaybackSnapshot()
            initialLoadCompleted = true
            errorMessage = getString(Res.string.player_error_torrent, state.message)
            controlsVisible = !playerControlsLocked
        }
    }

    LaunchedEffect(playbackSession.videoId) {
        subtitleDelayMs = PlayerTrackPreferenceStorage.loadSubtitleDelayMs(playbackSession.videoId) ?: 0
        subtitleAutoSyncState = SubtitleAutoSyncUiState()
    }

    LaunchedEffect(playerController, subtitleDelayMs) {
        playerController?.setSubtitleDelayMs(subtitleDelayMs)
    }

    LaunchedEffect(selectedAddonSubtitleId, useCustomSubtitles, activeSourceUrl) {
        subtitleAutoSyncState = SubtitleAutoSyncUiState()
    }

    LaunchedEffect(playerController, subtitleStyle, playerSettingsUiState.useLibass) {
        playerController?.applySubtitleStyle(subtitleStyle, playerSettingsUiState.useLibass)
    }

    val subtitlePreferenceKey = listOf(
        playerSettingsUiState.preferredSubtitleLanguage,
        playerSettingsUiState.secondaryPreferredSubtitleLanguage.orEmpty(),
        subtitleStyle.useForcedSubtitles,
    ).joinToString("|")
    var lastSubtitlePreferenceKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(
        playerController,
        subtitlePreferenceKey,
        preferredSubtitleSelectionApplied,
        selectedSubtitleIndex,
        selectedAddonSubtitleId,
        useCustomSubtitles,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        val preferenceChanged = lastSubtitlePreferenceKey != null &&
            lastSubtitlePreferenceKey != subtitlePreferenceKey
        lastSubtitlePreferenceKey = subtitlePreferenceKey

        controller.applySubtitlePreferences(
            preferredLanguage = playerSettingsUiState.preferredSubtitleLanguage,
            secondaryPreferredLanguage = playerSettingsUiState.secondaryPreferredSubtitleLanguage,
            useForcedSubtitles = subtitleStyle.useForcedSubtitles,
            autoSelectionApplied = preferredSubtitleSelectionApplied,
            hasActiveSubtitle = selectedSubtitleIndex >= 0 || selectedAddonSubtitleId != null,
            useCustomSubtitles = useCustomSubtitles,
        )

        if (preferenceChanged && !isUserExplicitSubtitleSelection) {
            preferredSubtitleSelectionApplied = false
            refreshTracks()
        }
    }

    LaunchedEffect(
        playerController,
        playerControllerSourceUrl,
        activeSourceUrl,
        title,
        activeStreamTitle,
        activeSeasonNumber,
        activeEpisodeNumber,
        activeEpisodeTitle,
        poster,
        background,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        if (playerControllerSourceUrl != activeSourceUrl) return@LaunchedEffect
        controller.updateNowPlayingMetadata(buildNowPlayingInfo())
    }

    LaunchedEffect(
        activeSourceUrl,
        addonSubtitleFetchKey,
    ) {
        if (activeSourceUrl.startsWith("file:") && externalSubtitles.isNotEmpty()) return@LaunchedEffect
        val fetchKey = addonSubtitleFetchKey
        if (fetchKey == null) {
            SubtitleRepository.clear()
            autoFetchedAddonSubtitlesForKey = null
            return@LaunchedEffect
        }
        if (autoFetchedAddonSubtitlesForKey == fetchKey) return@LaunchedEffect
        autoFetchedAddonSubtitlesForKey = fetchKey
        fetchAddonSubtitlesForActiveItem()
    }

    LaunchedEffect(playerController, playerControllerSourceUrl, activeSourceUrl, preferredAudioLanguageTargets) {
        if (playerControllerSourceUrl == activeSourceUrl) {
            applyPreferredAudioTrack(preferredAudioLanguageTargets)
        }
    }

    LaunchedEffect(playbackSnapshot.isLoading, playerController, preferredAudioLanguageTargets) {
        if (!playbackSnapshot.isLoading && playerController != null) {
            refreshTracks()
        }
    }

    LaunchedEffect(
        playerController,
        playbackSnapshot.isLoading,
        preferredAudioSelectionApplied,
        preferredSubtitleSelectionApplied,
        trackPreferenceRestoreApplied,
        addonSubtitles,
        isLoadingAddonSubtitles,
    ) {
        if (playerController == null || playbackSnapshot.isLoading) {
            return@LaunchedEffect
        }
        if (trackPreferenceRestoreApplied && preferredAudioSelectionApplied && preferredSubtitleSelectionApplied) {
            // Addon subtitles can complete after the initial preference pass.
            // Recheck the finished results; TrackActions only upgrades to a
            // higher-ranked option and retains explicit selections.
            if (!isLoadingAddonSubtitles && addonSubtitles.isNotEmpty() && !isUserExplicitSubtitleSelection) {
                refreshTracks()
            }
            return@LaunchedEffect
        }

        repeat(10) {
            refreshTracks()
            if (trackPreferenceRestoreApplied && preferredAudioSelectionApplied && preferredSubtitleSelectionApplied) {
                return@LaunchedEffect
            }
            delay(300)
        }
    }

    LaunchedEffect(
        playerController,
        playerControllerSourceUrl,
        playbackSnapshot.isLoading,
        playbackSnapshot.durationMs,
        activeInitialPositionMs,
        activeInitialProgressFraction,
        initialSeekApplied,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        if (playerControllerSourceUrl != activeSourceUrl) return@LaunchedEffect
        if (initialSeekApplied || playbackSnapshot.isLoading) return@LaunchedEffect

        val progressFraction = activeInitialProgressFraction
            ?.takeIf { it > 0f }
            ?.coerceIn(0f, 1f)
        val targetPositionMs = when {
            activeInitialPositionMs > 0L -> activeInitialPositionMs
            progressFraction != null && playbackSnapshot.durationMs > 0L -> {
                (playbackSnapshot.durationMs.toDouble() * progressFraction.toDouble()).toLong()
            }
            progressFraction != null -> return@LaunchedEffect
            else -> 0L
        }
        if (targetPositionMs <= 0L) {
            initialSeekApplied = true
            return@LaunchedEffect
        }
        if (isDesktop && activeInitialPositionMs > 0L) {
            initialSeekApplied = true
            return@LaunchedEffect
        }

        controller.seekTo(targetPositionMs)
        initialSeekApplied = true
    }

    BindPlayerUiVisibilityEffects()
    BindPlayerMetadataAndSkipEffects()
    BindLocalFingerprintEffects()

    DisposableEffect(playbackSession.videoId, activeSourceUrl, activeSourceAudioUrl) {
        val effectVideoId = playbackSession.videoId
        val effectSourceUrl = activeSourceUrl
        val effectSourceAudioUrl = activeSourceAudioUrl
        onDispose {
            if (
                playbackSession.videoId == effectVideoId &&
                activeSourceUrl == effectSourceUrl &&
                activeSourceAudioUrl == effectSourceAudioUrl
            ) {
                flushWatchProgress()
            }
        }
    }

    DisposableEffect(Unit) {
        PlayerStreamsRepository.pauseSearchForPlayback()
        onDispose {
            args.launchId?.let { launchId -> PlayerLaunchStore.update(launchId) { currentLaunch(it) } }
            playerController?.clearNowPlayingInfo()
            P2pStreamingEngine.stopStream()
            cancelNextEpisodePreload()
            PlayerStreamsRepository.clearAll()
        }
    }
}

@Composable
private fun PlayerScreenRuntime.BindPlayerUiVisibilityEffects() {
    LaunchedEffect(
        controlsVisible,
        controlsActivityTick,
        isScrubbingTimeline,
        playbackSnapshot.isPlaying,
        playbackSnapshot.isLoading,
        showParentalGuide,
        errorMessage,
    ) {
        if (
            !controlsVisible ||
            isScrubbingTimeline ||
            !playbackSnapshot.isPlaying ||
            playbackSnapshot.isLoading ||
            showParentalGuide ||
            errorMessage != null
        ) {
            return@LaunchedEffect
        }
        delay(3500)
        controlsVisible = false
    }

    LaunchedEffect(playerControlsLocked, lockedOverlayVisible) {
        if (!playerControlsLocked || !lockedOverlayVisible) return@LaunchedEffect
        delay(PlayerLockedOverlayDurationMs)
        lockedOverlayVisible = false
    }

    val pauseMetadataEligible = pauseMetadataEligible(
        enabled = playerSettingsUiState.pauseOverlayEnabled,
        hasPlaybackStarted = hasPlaybackStarted,
        snapshot = playbackSnapshot,
        hasError = errorMessage != null,
    )
    LaunchedEffect(pauseMetadataEligible) {
        pausedOverlayVisible = false
        if (!pauseMetadataEligible) return@LaunchedEffect
        delay(5000)
        pausedOverlayVisible = true
    }

    LaunchedEffect(
        playbackSnapshot.positionMs,
        playbackSnapshot.isPlaying,
        playbackSnapshot.isLoading,
        playbackSnapshot.isEnded,
        playbackSnapshot.durationMs,
    ) {
        if (playbackSnapshot.isEnded) {
            flushWatchProgress(TrackingScrobbleAction.STOP)
            previousIsPlaying = false
            pendingSeekScrobbleRestart = false
            return@LaunchedEffect
        }

        if (previousIsPlaying && !playbackSnapshot.isPlaying && !playbackSnapshot.isLoading) {
            pendingSeekScrobbleRestart = false
            flushWatchProgress(TrackingScrobbleAction.PAUSE)
        }

        if (playbackSnapshot.isPlaying &&
            (!previousIsPlaying || activeAddonPlayerEventTarget == null)
        ) {
            emitAddonPlayerEvent(AddonPlayerAction.START)
        }

        if (playbackSnapshot.isPlaying && canPersistPlaybackProgress() && pendingSeekScrobbleRestart) {
            pendingSeekScrobbleRestart = false
            if (hasRequestedScrobbleStartForCurrentItem) {
                emitTrackingSeekScrobbleStart()
            } else {
                emitTrackingScrobbleStart()
            }
        } else if (playbackSnapshot.isPlaying && canPersistPlaybackProgress() &&
            !hasRequestedScrobbleStartForCurrentItem
        ) {
            emitTrackingScrobbleStart()
        }

        if (!playbackSnapshot.isLoading) {
            previousIsPlaying = playbackSnapshot.isPlaying
        }
        if (playbackSnapshot.isPlaying) {
            persistPlaybackProgressTick()
        }
    }
}

@Composable
private fun PlayerScreenRuntime.BindPlayerMetadataAndSkipEffects() {
    val shuffleProfile by remember {
        EpisodeShuffleRepository.ensureLoaded()
        EpisodeShuffleRepository.uiState
    }.collectAsStateWithLifecycle()
    val shuffleSettings = remember(shuffleProfile, profileId, parentMetaId, parentMetaType) {
        val profile = if (profileId == com.nuvio.app.features.profiles.ProfileRepository.activeProfileId) shuffleProfile
            else EpisodeShuffleRepository.readProfile(profileId)
        profile.settings(parentMetaId, parentMetaType)
    }

    LaunchedEffect(activeVideoId, activeSeasonNumber, activeEpisodeNumber, parentMetaId, parentMetaType) {
        parentalWarnings = emptyList()
        showParentalGuide = false
        parentalGuideHasShown = false
        playbackStartedForParentalGuide = false

        val imdbId = resolveParentalGuideImdbId() ?: return@LaunchedEffect
        val guide = ParentalGuideRepository.getParentalGuide(imdbId) ?: return@LaunchedEffect
        parentalWarnings = buildParentalWarnings(guide, parentalGuideLabels)

        if (playbackSnapshot.isPlaying) {
            tryShowParentalGuide()
        }
    }

    LaunchedEffect(playbackSnapshot.isPlaying, parentalWarnings) {
        if (playbackSnapshot.isPlaying) {
            tryShowParentalGuide()
        }
    }

    LaunchedEffect(
        activeVideoId,
        activeSeasonNumber,
        activeEpisodeNumber,
        parentMetaId,
        parentMetaType,
        contentType,
        activeSourceUrl,
        p2pResolvedSourceUrl,
        profileId,
        privatePlayback,
        playerSettingsUiState.skipIntroEnabled,
        playerSettingsUiState.animeSkipEnabled,
        playerSettingsUiState.animeSkipClientId,
        playerMeta?.imdbId,
        metaUiState.meta?.imdbId,
    ) {
        providerSkipIntervals = emptyList()
        skipLookupComplete = false
        skipIntervals = emptyList()
        autoSkippedIntervals.clear()
        lastManualSkipSeekPositions = null
        activeSkipInterval = null
        skipIntervalDismissed = false
        autoSkippedIntervalKeys.clear()
        playerNotificationMessage = ""
        showNextEpisodeCard = false
        nextEpisodeCardDismissed = false
        cancelNextEpisodeAutoPlay()

        if (!playerSettingsUiState.skipIntroEnabled) return@LaunchedEffect

        val metadataImdbId = (metaUiState.meta ?: playerMeta)
            ?.takeIf { it.id == parentMetaId }
            ?.imdbId
        val lookupPlaybackKey = activePlaybackKey
        val lookupSource = currentSkipSourceUrl()
        providerSkipIntervals = SkipIntroRepository.getSkipIntervalsForContent(
            mediaType = contentType ?: parentMetaType,
            contentId = parentMetaId,
            videoId = activeVideoId,
            metadataImdbId = metadataImdbId,
            season = activeSeasonNumber,
            episode = activeEpisodeNumber,
            playback = SkipPlaybackLookup(
                awaitDurationMs = {
                    snapshotFlow {
                        playbackSnapshot.durationMs.takeIf {
                            playbackSnapshotKey == lookupPlaybackKey &&
                                playerControllerSourceUrl == lookupSource && it > 0 &&
                                !isShortPlaceholderDuration(it)
                        } ?: 0L
                    }.first { it > 0 }
                },
                publish = { intervals ->
                    if (activePlaybackKey == lookupPlaybackKey && currentSkipSourceUrl() == lookupSource) {
                        providerSkipIntervals = intervals
                    }
                },
            ),
        )
        skipLookupComplete = true
    }

    LaunchedEffect(
        providerSkipIntervals,
        localFingerprintIntervals,
        localFingerprintBinding,
        selectedAudioIndex,
        activePlaybackKey,
        profileId,
        privatePlayback,
        playerController,
        playerControllerSourceUrl,
        activeSourceUrl,
        p2pResolvedSourceUrl,
        playbackSnapshot.durationMs,
        playbackSnapshot.isLoading,
        playerSettingsUiState.skipIntroEnabled,
    ) {
        if (!playerSettingsUiState.skipIntroEnabled ||
            playerControllerSourceUrl != currentSkipSourceUrl() || playbackSnapshot.durationMs <= 0
        ) {
            skipIntervals = emptyList()
            return@LaunchedEffect
        }
        // Keep the current file's alignment and button dismissal during buffering.
        if (playbackSnapshot.isLoading) return@LaunchedEffect
        // Some players publish container chapters shortly after the duration becomes available.
        repeat(3) { attempt ->
            val chapters = playerController?.getPlaybackChapters().orEmpty()
            skipIntervals = resolvePlaybackSkipIntervals(
                providerIntervals = providerSkipIntervals + validFingerprintIntervals(),
                chapters = chapters,
                durationMs = playbackSnapshot.durationMs,
                isMovie = (contentType ?: parentMetaType).equals("movie", ignoreCase = true),
            )
            if (chapters.isNotEmpty() || attempt == 2) return@LaunchedEffect
            delay(1_000)
        }
    }

    LaunchedEffect(
        playbackSnapshot.positionMs,
        playbackSnapshot.isLoading,
        skipIntervals,
        skipLookupComplete,
        playerSettingsUiState.autoSkipSegmentTypes,
        playerController,
        initialLoadCompleted,
        activeInitialPositionMs,
        activeInitialProgressFraction,
        playbackSnapshot.durationMs,
        playbackSnapshot.isPlaying,
        playerSettingsUiState.skipIntroEnabled,
        isScrubbingTimeline,
        initialSeekApplied,
        lastManualSkipSeekPositions,
        playerControllerSourceUrl,
        activeSourceUrl,
        p2pResolvedSourceUrl,
    ) {
        if (skipIntervals.isEmpty()) {
            activeSkipInterval = null
            return@LaunchedEffect
        }
        val initialProgressFraction = activeInitialProgressFraction
        val initialPlaybackPositionMs = when {
            activeInitialPositionMs > 0L -> activeInitialPositionMs
            initialProgressFraction != null && playbackSnapshot.durationMs > 0L -> {
                val fraction = initialProgressFraction.coerceIn(0f, 1f)
                (playbackSnapshot.durationMs.toDouble() * fraction.toDouble()).toLong()
            }
            else -> 0L
        }
        autoSkippedIntervalKeys += skipIntervals.autoSkipKeysCompletedBy(initialPlaybackPositionMs)
        val positionSec = playbackSnapshot.positionMs / 1000.0
        lastManualSkipSeekPositions?.let { (fromMs, toMs) ->
            autoSkippedIntervals += skipIntervals.intervalsAtSeekPositions(fromMs, toMs)
        }
        val current = skipIntervals.firstOrNull { interval ->
            (!interval.isLocalFingerprint() || interval in validFingerprintIntervals()) &&
            positionSec >= interval.startTime && positionSec < interval.endTime &&
                interval.internalSkipAction(skipIntervals, playbackSnapshot.durationMs) != null
        }
        if (current != activeSkipInterval) {
            activeSkipInterval = current
            if (current != null) skipIntervalDismissed = false
        }
        if (current != null) {
            val segmentType = AutoSkipSegmentType.fromSkipIntervalType(current.type)
            val intervalKey = current.autoSkipKey()
            val controller = playerController
            if (
                playerControllerSourceUrl == currentSkipSourceUrl() &&
                playerSettingsUiState.skipIntroEnabled &&
                playbackSnapshot.isPlaying &&
                !isScrubbingTimeline && initialSeekApplied &&
                current.shouldAutoSkip(playerSettingsUiState.autoSkipSegmentTypes) &&
                (skipLookupComplete || current.provider == "chapters") &&
                autoSkippedIntervals.none { previous ->
                    AutoSkipSegmentType.fromSkipIntervalType(previous.type) == segmentType &&
                        previous.startTime < current.endTime && current.startTime < previous.endTime
                } &&
                initialLoadCompleted &&
                !playbackSnapshot.isLoading &&
                controller != null &&
                segmentType != null &&
                segmentType in playerSettingsUiState.autoSkipSegmentTypes &&
                intervalKey !in autoSkippedIntervalKeys
            ) {
                val durationMs = playbackSnapshot.durationMs
                val rawMs = current.internalSkipAction(skipIntervals, durationMs)?.targetMs ?: return@LaunchedEffect
                val seekPositionMs = if (durationMs > 0L) rawMs.coerceAtMost(durationMs - 1) else rawMs
                val notification = current.autoSkipNotificationMessage(seekPositionMs)
                if (!controller.trySeekTo(seekPositionMs)) return@LaunchedEffect
                autoSkippedIntervalKeys.add(intervalKey)
                autoSkippedIntervals.add(current)
                scheduleProgressSyncAfterSeek()
                skipIntervalDismissed = true
                notification?.let { NuvioToastController.show(it, AUTO_SKIP_NOTIFICATION_DURATION_MS) }
            }
        }
    }

    LaunchedEffect(
        playerMetaVideos,
        shuffleSettings,
        profileId,
        parentMetaId,
        activeSeasonNumber,
        activeEpisodeNumber,
        watchProgressUiState.entries,
        watchedUiState.watchedKeys,
    ) {
        if (!isSeries || playerMetaVideos.isEmpty()) {
            nextEpisodeInfo = null
            return@LaunchedEffect
        }
        val curSeason = activeSeasonNumber ?: return@LaunchedEffect
        val curEpisode = activeEpisodeNumber ?: return@LaunchedEffect
        val nextVideo = if (shuffleSettings.enabled) {
            EpisodeShuffleRepository.shuffle.select(
                profileId, parentMetaId, playerMetaVideos, shuffleSettings.includeWatched,
                watchedShuffleEpisodes(parentMetaId, parentMetaType, playerMetaVideos, watchedUiState.watchedKeys),
                shuffleEpisodeProgress(parentMetaId, watchProgressUiState.entries),
                ShuffleSurface.PLAYBACK, current = curSeason to curEpisode,
            )
        } else {
            EpisodeShuffleRepository.shuffle.clearSelection(profileId, parentMetaId, ShuffleSurface.PLAYBACK)
            PlayerNextEpisodeRules.resolveNextEpisode(
                videos = playerMetaVideos,
                currentSeason = curSeason,
                currentEpisode = curEpisode,
            )
        }
        val nextSeason = nextVideo?.season
        val nextEpisode = nextVideo?.episode
        nextEpisodeInfo = if (nextVideo != null && nextSeason != null && nextEpisode != null) {
            val playbackVideoId = buildPlaybackVideoId(
                parentMetaId = parentMetaId,
                seasonNumber = nextSeason,
                episodeNumber = nextEpisode,
                fallbackVideoId = nextVideo.id,
            )
            val isWatched = watchProgressUiState.progressForVideo(
                videoId = playbackVideoId,
                parentMetaId = parentMetaId,
                seasonNumber = nextSeason,
                episodeNumber = nextEpisode,
            )?.isEffectivelyCompleted == true || WatchingState.isEpisodeWatched(
                watchedKeys = watchedUiState.watchedKeys,
                metaType = parentMetaType,
                metaId = parentMetaId,
                episode = nextVideo,
            )
            NextEpisodeInfo(
                videoId = nextVideo.id,
                season = nextSeason,
                episode = nextEpisode,
                title = nextVideo.title,
                thumbnail = nextVideo.thumbnail,
                overview = nextVideo.overview,
                released = nextVideo.released,
                hasAired = PlayerNextEpisodeRules.hasEpisodeAired(nextVideo.released),
                isWatched = isWatched,
                unairedMessage = if (!PlayerNextEpisodeRules.hasEpisodeAired(nextVideo.released)) {
                    "$airsPrefix ${nextVideo.released ?: tbaLabel}"
                } else null,
            )
        } else null
    }

    LaunchedEffect(
        activePlaybackKey,
        playbackSnapshot,
        playbackSnapshotKey,
        initialSeekApplied,
        isScrubbingTimeline,
        errorMessage,
        nextEpisodeInfo,
        skipIntervals,
        playerSettingsUiState.nextEpisodeThresholdMode,
        playerSettingsUiState.nextEpisodeThresholdPercent,
        playerSettingsUiState.nextEpisodeThresholdMinutesBeforeEnd,
        playerSettingsUiState.streamAutoPlayNextEpisodeEnabled,
        nextEpisodeCardDismissed,
    ) {
        val shouldShow = nextEpisodeInfo != null && !nextEpisodeCardDismissed && isAtNextEpisodeThreshold()
        val shouldAutoPlay = shouldShow && isAtNextEpisodeAutoPlayThreshold()
        if (nextEpisodeAutoPlayAutomatic &&
            (!shouldAutoPlay || !playerSettingsUiState.streamAutoPlayNextEpisodeEnabled)
        ) {
            cancelNextEpisodeAutoPlay()
        }
        if (shouldShow && !showNextEpisodeCard) {
            showNextEpisodeCard = true
        } else if (!shouldShow) {
            showNextEpisodeCard = false
        }
        if (shouldAutoPlay && playerSettingsUiState.streamAutoPlayNextEpisodeEnabled &&
            nextEpisodeInfo?.hasAired == true && !nextEpisodeAutoPlayAutomatic &&
            !nextEpisodeAutoPlaySearching && nextEpisodeAutoPlayCountdown == null
        ) {
            playNextEpisode(automatic = true)
        }
    }
}

private fun PlayerScreenRuntime.buildNowPlayingInfo(): PlayerNowPlayingInfo {
    val isEpisode = activeSeasonNumber != null && activeEpisodeNumber != null
    return PlayerNowPlayingInfo(
        title = title.ifBlank { activeStreamTitle },
        subtitle = buildNowPlayingSubtitle(
            isEpisode = isEpisode,
            seasonNumber = activeSeasonNumber,
            episodeNumber = activeEpisodeNumber,
            episodeTitle = activeEpisodeTitle,
        ),
        artworkUrl = firstNonBlankUrl(poster, background),
    )
}

private fun buildNowPlayingSubtitle(
    isEpisode: Boolean,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
): String? {
    if (!isEpisode) return null

    val episodeParts = buildList {
        localizedSeasonEpisodeCode(seasonNumber, episodeNumber)?.let { add(it) }
        episodeTitle?.takeIf { it.isNotBlank() }?.let { add(it) }
    }

    return when (episodeParts.size) {
        0 -> null
        1 -> episodeParts.first()
        else -> "${episodeParts[0]} - ${episodeParts[1]}"
    }
}

private fun firstNonBlankUrl(vararg values: String?): String? =
    values.firstOrNull { !it.isNullOrBlank() }?.trim()

internal fun PlayerScreenRuntime.removeFailedStreamFromCache() {
    // A private launch must not change reusable stream metadata for normal playback.
    if (privatePlayback) return
    val currentVideoId = activeVideoId ?: return
    val cacheKey = StreamLinkCacheRepository.contentKey(
        type = contentType ?: parentMetaType,
        videoId = currentVideoId,
        parentMetaId = parentMetaId,
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
    )
    StreamLinkCacheRepository.remove(cacheKey)
}

internal fun PlayerScreenRuntime.tryRefreshCredentialedSourceAfterError(message: String?): Boolean {
    val failedUrl = activeSourceUrl
    if (!failedUrl.hasLikelyExpiringPlaybackCredentials()) return false
    if (credentialRefreshJob?.isActive == true) return true
    if (credentialRefreshAttemptedSourceUrl == failedUrl) return false

    val currentVideoId = activeVideoId ?: return false
    credentialRefreshAttemptedSourceUrl = failedUrl
    removeFailedStreamFromCache()

    val savedPositionMs = playbackSnapshot.positionMs.coerceAtLeast(0L)
    val expectedProviderAddonId = activeProviderAddonId
    val expectedProviderName = activeProviderName
    val expectedStreamTitle = activeStreamTitle
    val expectedBingeGroup = currentStreamBingeGroup
    val type = contentType ?: parentMetaType
    val season = activeSeasonNumber
    val episode = activeEpisodeNumber

    errorMessage = null
    controlsVisible = !playerControlsLocked

    credentialRefreshJob = scope.launch {
        try {
            PlayerStreamsRepository.loadSources(
                type = type,
                videoId = currentVideoId,
                season = season,
                episode = episode,
                forceRefresh = true,
            )

            var refreshedStream: StreamItem? = null
            var pollCount = 0
            while (pollCount < CREDENTIAL_REFRESH_POLL_COUNT && refreshedStream == null) {
                val state = PlayerStreamsRepository.sourceState.value
                refreshedStream = findCredentialRefreshCandidate(
                    streams = state.groups.flatMap { it.streams },
                    failedUrl = failedUrl,
                    expectedProviderAddonId = expectedProviderAddonId,
                    expectedProviderName = expectedProviderName,
                    expectedStreamTitle = expectedStreamTitle,
                    expectedBingeGroup = expectedBingeGroup,
                )
                if (
                    refreshedStream != null ||
                    state.emptyStateReason != null ||
                    (!state.isAnyLoading && state.groups.isNotEmpty())
                ) {
                    break
                }
                delay(CREDENTIAL_REFRESH_POLL_INTERVAL_MS)
                pollCount++
            }

            val stream = refreshedStream
            if (stream == null) {
                errorMessage = message
                controlsVisible = !playerControlsLocked
                return@launch
            }

            val refreshedUrl = stream.playableDirectUrl
            if (refreshedUrl.isNullOrBlank() || refreshedUrl == failedUrl) {
                errorMessage = message
                controlsVisible = !playerControlsLocked
                return@launch
            }

            flushWatchProgress()
            stopActiveP2pStream()
            activeSourceUrl = refreshedUrl
            activeSourceAudioUrl = null
            externalSubtitles = stream.externalSubtitles
            activeSubtitleRequestExtra = stream.subtitleRequestExtra()
            activeSourceHeaders = sanitizePlaybackHeaders(stream.behaviorHints.proxyHeaders?.request)
            activeSourceResponseHeaders = sanitizePlaybackResponseHeaders(stream.behaviorHints.proxyHeaders?.response)
            activeStreamType = stream.streamType
            activeStreamTitle = stream.streamLabel
            activeStreamSubtitle = stream.streamSubtitle
            activeProviderName = stream.addonName
            activeProviderAddonId = stream.addonId
            currentStreamBingeGroup = stream.behaviorHints.bingeGroup
            activeInitialPositionMs = savedPositionMs
            activeInitialProgressFraction = null
            showSourcesPanel = false
            controlsVisible = true
        } finally {
            PlayerStreamsRepository.stopSourcesLoading()
        }
    }
    return true
}

private fun findCredentialRefreshCandidate(
    streams: List<StreamItem>,
    failedUrl: String,
    expectedProviderAddonId: String?,
    expectedProviderName: String,
    expectedStreamTitle: String,
    expectedBingeGroup: String?,
): StreamItem? =
    streams
        .asSequence()
        .mapNotNull { stream ->
            val refreshedUrl = stream.playableDirectUrl?.takeIf { it.isNotBlank() && it != failedUrl }
                ?: return@mapNotNull null
            val providerMatches = if (!expectedProviderAddonId.isNullOrBlank()) {
                stream.addonId == expectedProviderAddonId
            } else {
                stream.addonName == expectedProviderName
            }
            if (!providerMatches) return@mapNotNull null

            var score = 100
            if (stream.streamLabel == expectedStreamTitle) score += 40
            if (!expectedBingeGroup.isNullOrBlank() && stream.behaviorHints.bingeGroup == expectedBingeGroup) {
                score += 20
            }
            if (refreshedUrl.hasLikelyExpiringPlaybackCredentials()) score += 5
            score to stream
        }
        .maxByOrNull { (score, _) -> score }
        ?.second

private const val CREDENTIAL_REFRESH_POLL_COUNT = 30
private const val CREDENTIAL_REFRESH_POLL_INTERVAL_MS = 500L
