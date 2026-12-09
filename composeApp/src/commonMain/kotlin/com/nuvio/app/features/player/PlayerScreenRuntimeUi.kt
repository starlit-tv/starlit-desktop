package com.nuvio.app.features.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.remote.DesktopRemote
import com.nuvio.app.features.remote.StarlitRemoteHandoff
import com.nuvio.app.features.remote.StarlitTvPlayback
import com.nuvio.app.features.remote.RemoteChoice
import com.nuvio.app.features.remote.RemotePlayback
import com.nuvio.app.features.remote.RemotePlaybackHandoff
import com.nuvio.app.features.remote.newRemotePlaybackId
import com.nuvio.app.features.remote.remoteAudioTrackId
import com.nuvio.app.features.remote.isAllowedFor
import com.nuvio.app.features.remote.REMOTE_MAX_VOLUME_LEVEL
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import co.touchlab.kermit.Logger
import com.nuvio.app.core.format.formatReleaseDateForDisplay
import com.nuvio.app.core.i18n.localizedByteUnit
import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.PresenceSnapshot
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.themePalette
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.simkl.SimklAuthRepository
import com.nuvio.app.features.p2p.P2pStreamingState
import com.nuvio.app.features.p2p.formatP2pMegabytes
import com.nuvio.app.features.p2p.formatP2pSpeed
import com.nuvio.app.features.player.skip.SkipIntroRepository
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.isSelectableForPlayback
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watchorder.PlayerWatchOrderSuggestion
import com.nuvio.app.features.watchorder.shouldOfferFranchiseContinuation
import com.nuvio.app.features.watching.application.WatchingState
import com.nuvio.app.isDesktop
import com.nuvio.app.features.player.skip.internalSkipAction
import com.nuvio.app.features.player.skip.isLocalFingerprint
import com.nuvio.app.isIos
import com.nuvio.app.features.downloads.DownloadsRepository
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

private val playerControlsLog = Logger.withTag("PlayerControls")

@Composable
internal fun PlayerScreenRuntime.RenderPlayerRuntimeUi() {
    val runtime = this
    val systemBackRegistration = args.onSystemBackHandlerChanged
    DisposableEffect(runtime, systemBackRegistration) {
        systemBackRegistration { runtime.requestBack() }
        onDispose { systemBackRegistration(null) }
    }
    val isInPip = rememberIsInPictureInPicture()
    val displayedPositionMs = scrubbingPositionMs ?: playbackSnapshot.positionMs
    val seasonNumber = activeSeasonNumber
    val episodeNumber = activeEpisodeNumber
    val episodeTitle = activeEpisodeTitle
    val isEpisode = seasonNumber != null && episodeNumber != null

    LaunchedEffect(runtime.title, runtime.poster, seasonNumber, episodeNumber, episodeTitle, playbackSnapshot.isPlaying) {
        val episodeLabel = if (isEpisode) {
            val base = "S${seasonNumber}E${episodeNumber}"
            if (!episodeTitle.isNullOrBlank()) "$base - $episodeTitle" else base
        } else {
            null
        }
        AppPresenceState.publish(
            PresenceSnapshot.Player(
                title = runtime.title,
                episodeLabel = episodeLabel,
                posterUrl = runtime.poster,
                isPlaying = playbackSnapshot.isPlaying,
                positionMs = playbackSnapshot.positionMs,
                durationMs = playbackSnapshot.durationMs,
            ),
        )
    }

    val currentGestureFeedback = liveGestureFeedback ?: gestureFeedback
    val isP2pPlaybackActive = activeTorrentInfoHash != null
    val p2pConnecting = p2pStreamingState as? P2pStreamingState.Connecting
    val p2pStats = p2pStreamingState as? P2pStreamingState.Streaming
    val p2pPeerInfo = p2pStats?.let { stats ->
        org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_peer_info,
            stats.seeds,
            stats.peers,
        )
    }
    val p2pDownloadSpeed = p2pStats?.let { formatP2pSpeed(it.downloadSpeed) }
    val p2pLoadingBytes = p2pStats?.let { maxOf(it.downloadedBytes, it.deliveredBytes) } ?: 0L
    val connectingPeerInfo = p2pConnecting?.let { state ->
        org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_peer_info,
            state.seeds,
            state.peers,
        )
    }
    val p2pInitialLoadingMessage = when {
        !isP2pPlaybackActive || initialLoadCompleted -> null
        p2pConnecting != null -> {
            if (p2pSettingsUiState.hideTorrentStats) {
                p2pConnectingPhaseLabel(p2pConnecting.phase)
            } else {
                org.jetbrains.compose.resources.stringResource(
                    nuvio.composeapp.generated.resources.Res.string.player_torrent_connecting_status,
                    p2pConnectingPhaseLabel(p2pConnecting.phase),
                    connectingPeerInfo.orEmpty(),
                    formatP2pSpeed(p2pConnecting.downloadSpeed),
                )
            }
        }
        p2pStats != null -> {
            if (p2pSettingsUiState.hideTorrentStats) {
                null
            } else {
                org.jetbrains.compose.resources.stringResource(
                    nuvio.composeapp.generated.resources.Res.string.player_torrent_loading_status,
                    formatP2pMegabytes(p2pLoadingBytes),
                    p2pPeerInfo.orEmpty(),
                    p2pDownloadSpeed.orEmpty(),
                )
            }
        }
        else -> org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_starting_engine,
        )
    }
    val bufferedAheadMs = (playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs)
        .coerceAtLeast(0L)
    val p2pInitialLoadingProgress = when {
        !isP2pPlaybackActive || initialLoadCompleted || p2pStats == null -> null
        else -> p2pInitialLoadingProgress(
            bufferedAheadMs = bufferedAheadMs,
            downloadedBytes = p2pStats.downloadedBytes,
            deliveredBytes = p2pStats.deliveredBytes,
        )
    }
    val showP2pRebufferStats = isP2pPlaybackActive &&
        initialLoadCompleted &&
        playbackSnapshot.isLoading &&
        p2pStats != null &&
        !p2pSettingsUiState.hideTorrentStats
    val p2pRebufferMessage = when {
        !showP2pRebufferStats -> null
        else -> {
            val bufferedSeconds = ((playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs) / 1000L)
                .coerceAtLeast(0L)
            "${bufferedSeconds}s buffered · ${p2pPeerInfo.orEmpty()} · ${p2pDownloadSpeed.orEmpty()}"
        }
    }
    val p2pRebufferProgress = when {
        !showP2pRebufferStats -> null
        else -> {
            val bufferedSeconds = ((playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs) / 1000f)
                .coerceAtLeast(0f)
            (bufferedSeconds / 10f).coerceIn(0f, 1f)
        }
    }
    val playerSurfaceSourceUrl = if (isP2pPlaybackActive) p2pResolvedSourceUrl else activeSourceUrl
    val initialPositionRequestKey = currentInitialPositionRequestKey()
    val currentPlayerSurfaceSource = playerSurfaceSourceUrl?.let { sourceUrl ->
        PlayerSurfaceSource(
            sourceUrl = sourceUrl,
            sourceAudioUrl = activeSourceAudioUrl,
            sourceHeaders = activeSourceHeaders,
            sourceResponseHeaders = activeSourceResponseHeaders,
            externalSubtitles = externalSubtitles,
            streamType = activeStreamType,
            initialPositionMs = activeInitialPositionMs.takeIf { it > 0L },
            initialPositionRequestKey = initialPositionRequestKey,
        )
    }
    val renderPlayerSurface = shouldRenderPlayerSurface(
        hasCurrentSource = currentPlayerSurfaceSource != null,
        hasLifecycleController = playerLifecycleController != null,
        releaseInFlight = playerReleaseSurfaceRetention.inFlight,
        desktop = isDesktop,
    )
    val openingOverlayWanted = playerSettingsUiState.showLoadingOverlay &&
        !initialLoadCompleted &&
        errorMessage == null
    val episodeText = if (seasonNumber != null && episodeNumber != null && !episodeTitle.isNullOrBlank()) {
        stringResource(
            Res.string.compose_player_episode_title_format,
            seasonNumber,
            episodeNumber,
            episodeTitle.orEmpty(),
        )
    } else {
        ""
    }
    val allFilterLabel = stringResource(Res.string.collections_tab_all)
    val playingLabel = stringResource(Res.string.compose_player_playing)
    val sourceFilters = buildPlayerControlFilters(
        allLabel = allFilterLabel,
        selectedFilter = null,
    )
    val sourceItems = buildPlayerControlSourceItems()
    val episodeItems = buildPlayerControlEpisodeItems()
    val episodeSeasons = buildPlayerControlSeasonItems(episodeItems)
    val episodeStreamFilters = buildPlayerControlEpisodeStreamFilters(
        allLabel = allFilterLabel,
        selectedFilter = null,
    )
    val episodeStreamItems = buildPlayerControlEpisodeStreamItems()
    val playerControlAddonSubtitles = buildPlayerControlAddonSubtitleItems()
    val playerControlSubtitleSelection = buildPlayerControlSubtitleSelection()
    val playerControlAutoSyncCues = buildPlayerControlSubtitleCueItems()
    val themeColors = MaterialTheme.nuvio.colors
    val selectedEpisodeLabel = episodeStreamsPanelState.selectedEpisode?.let { selected ->
        val selectedCode = selected.playerControlsEpisodeCode()
        buildString {
            append(selectedCode)
            if (selected.title.isNotBlank()) {
                if (isNotEmpty()) append(" • ")
                append(selected.title)
            }
        }
    }.orEmpty()
    val nativeSkipInterval = activeSkipInterval.takeIf {
        initialLoadCompleted && !pausedOverlayVisible && !skipIntervalDismissed
    }
    val nativeSkipAction = nativeSkipInterval?.internalSkipAction(skipIntervals, playbackSnapshot.durationMs)
    val nextEpisodeForControls = nextEpisodeInfo.takeIf { 
        isSeries && (showNextEpisodeCard || nextEpisodeAutoPlaySearching || nextEpisodeAutoPlayCountdown != null) 
    }
    val nextEpisodeStatus = when {
        nextEpisodeForControls == null -> ""
        !nextEpisodeForControls.hasAired && !nextEpisodeForControls.unairedMessage.isNullOrBlank() ->
            nextEpisodeForControls.unairedMessage.orEmpty()
        nextEpisodeAutoPlaySearching -> stringResource(Res.string.player_next_episode_finding_source)
        !nextEpisodeAutoPlaySourceName.isNullOrBlank() && nextEpisodeAutoPlayCountdown != null ->
            stringResource(
                Res.string.player_next_episode_playing_via_countdown,
                nextEpisodeAutoPlaySourceName.orEmpty(),
                nextEpisodeAutoPlayCountdown ?: 0,
            )
        else -> ""
    }
    val playerControlsState = PlayerControlsState(
        title = title,
        shortSeekSeconds = playerSettingsUiState.shortSeekSeconds,
        mediumSeekSeconds = playerSettingsUiState.mediumSeekSeconds,
        longSeekSeconds = playerSettingsUiState.longSeekSeconds,
        controlsScalePercent = playerSettingsUiState.controlsScalePercent,
        episodeText = if (hasPlaybackStarted) episodeText else "",
        streamTitle = activeStreamTitle,
        providerName = activeProviderName,
        pauseOverlayEnabled = playerSettingsUiState.pauseOverlayEnabled && hasPlaybackStarted,
        pauseOverlayWatchingLabel = stringResource(Res.string.compose_player_youre_watching),
        pauseOverlayLogo = logo,
        pauseOverlayEpisodeInfo = if (seasonNumber != null && episodeNumber != null) {
            stringResource(Res.string.compose_player_episode_code_full, seasonNumber, episodeNumber)
        } else {
            activeProviderName
        },
        pauseOverlayEpisodeTitle = activeEpisodeTitle.orEmpty(),
        pauseOverlayDescription = (activePauseDescription ?: activeStreamSubtitle).orEmpty(),
        resizeModeLabel = stringResource(resizeMode.labelRes),
        playbackSpeedLabel = formatPlaybackSpeedLabel(playbackSnapshot.playbackSpeed),
        subtitlesLabel = stringResource(Res.string.compose_player_subs),
        audioLabel = stringResource(Res.string.compose_player_audio),
        sourcesLabel = stringResource(Res.string.compose_player_sources),
        episodesLabel = stringResource(Res.string.compose_player_episodes),
        externalPlayerLabel = stringResource(Res.string.streams_open_external_player),
        playLabel = stringResource(Res.string.detail_btn_play),
        pauseLabel = stringResource(Res.string.compose_action_pause),
        closeLabel = stringResource(Res.string.compose_player_close),
        mutedLabel = stringResource(Res.string.compose_player_muted),
        volumeLevelLabelFormat = stringResource(Res.string.compose_player_volume_level, "%s"),
        lockLabel = stringResource(Res.string.compose_player_lock_controls),
        unlockLabel = stringResource(Res.string.compose_player_unlock_controls),
        submitIntroLabel = stringResource(Res.string.submit_intro_action),
        videoSettingsLabel = stringResource(Res.string.player_action_video_settings),
        tapToUnlockLabel = stringResource(Res.string.compose_player_tap_to_unlock),
        pipLabel = stringResource(Res.string.compose_player_picture_in_picture),
        pipPlaceholderTitle = stringResource(Res.string.compose_player_pip_placeholder_title),
        pipRestoreLabel = stringResource(Res.string.compose_player_pip_restore),
        pipWindowTitle = stringResource(Res.string.compose_player_pip_window_title),
        playbackErrorTitle = stringResource(Res.string.compose_player_playback_error),
        playbackErrorMessage = errorMessage.orEmpty(),
        playbackErrorActionLabel = stringResource(Res.string.compose_player_go_back),
        sourcesPanelTitle = stringResource(Res.string.compose_player_panel_sources),
        episodesPanelTitle = stringResource(Res.string.compose_player_panel_episodes),
        streamsPanelTitle = stringResource(Res.string.compose_player_panel_streams),
        allFilterLabel = allFilterLabel,
        reloadLabel = stringResource(Res.string.compose_action_reload),
        backLabel = stringResource(Res.string.action_back),
        panelCloseLabel = stringResource(Res.string.action_close),
        cancelLabel = stringResource(Res.string.action_cancel),
        playingLabel = playingLabel,
        noStreamsLabel = stringResource(Res.string.compose_player_no_streams_found),
        noEpisodesLabel = stringResource(Res.string.compose_player_no_episodes_available),
        submitIntroPanelTitle = stringResource(Res.string.submit_intro_title),
        submitIntroSegmentTypeLabel = stringResource(Res.string.submit_intro_segment_type_label),
        submitIntroSegmentIntroLabel = stringResource(Res.string.submit_intro_segment_intro),
        submitIntroSegmentRecapLabel = stringResource(Res.string.submit_intro_segment_recap),
        submitIntroSegmentOutroLabel = stringResource(Res.string.submit_intro_segment_outro),
        submitIntroStartTimeLabel = stringResource(Res.string.submit_intro_start_time_label),
        submitIntroEndTimeLabel = stringResource(Res.string.submit_intro_end_time_label),
        submitIntroCaptureLabel = stringResource(Res.string.submit_intro_capture_button),
        submitIntroSubmitLabel = stringResource(Res.string.submit_intro_button_submit),
        p2pConsentTitle = stringResource(Res.string.p2p_consent_title),
        p2pConsentBody = stringResource(Res.string.p2p_consent_body),
        p2pConsentEnableLabel = stringResource(Res.string.p2p_consent_enable),
        p2pConsentCancelLabel = stringResource(Res.string.p2p_consent_cancel),
        speedPanelTitle = stringResource(Res.string.compose_player_playback_speed),
        audioTracksPanelTitle = stringResource(Res.string.compose_player_audio_tracks),
        noAudioTracksLabel = stringResource(Res.string.compose_player_no_audio_tracks_available),
        tracksPanelTitle = stringResource(Res.string.player_tracks_title),
        audioSectionLabel = stringResource(Res.string.compose_player_audio),
        trackBadgeSdhLabel = stringResource(Res.string.player_track_badge_sdh),
        trackBadgeCommentaryLabel = stringResource(Res.string.player_track_badge_commentary),
        trackBadgeOriginalLabel = stringResource(Res.string.player_track_badge_original),
        trackBadgeDescriptionLabel = stringResource(Res.string.player_track_badge_description),
        subtitlesPanelTitle = stringResource(Res.string.compose_player_subtitles),
        subtitleLanguagesLabel = stringResource(Res.string.compose_player_languages),
        subtitleBuiltInTabLabel = stringResource(Res.string.compose_player_built_in),
        subtitleAddonsTabLabel = stringResource(Res.string.addon_title),
        subtitleStyleTabLabel = stringResource(Res.string.compose_player_style),
        customSubtitleStyleLabel = stringResource(Res.string.compose_player_use_custom_styling),
        forcedLabel = stringResource(Res.string.settings_playback_option_forced),
        noneLabel = stringResource(Res.string.compose_player_none),
        fetchSubtitlesLabel = stringResource(Res.string.compose_player_fetch_subtitles),
        subtitleDelayLabel = stringResource(Res.string.compose_player_subtitle_delay),
        resetLabel = stringResource(Res.string.compose_player_reset),
        autoSyncLabel = stringResource(Res.string.compose_player_auto_sync),
        reloadSmallLabel = stringResource(Res.string.compose_player_reload),
        captureLineLabel = stringResource(Res.string.compose_player_capture_line),
        selectAddonSubtitleFirstLabel = stringResource(Res.string.compose_player_select_addon_subtitle_first),
        loadingSubtitleLinesLabel = stringResource(Res.string.compose_player_loading_lines),
        fontSizeLabel = stringResource(Res.string.compose_player_font_size),
        outlineLabel = stringResource(Res.string.compose_player_outline),
        boldLabel = stringResource(Res.string.compose_player_bold),
        bottomOffsetLabel = stringResource(Res.string.compose_player_bottom_offset),
        colorLabel = stringResource(Res.string.compose_player_color),
        textOpacityLabel = stringResource(Res.string.compose_player_text_opacity),
        outlineColorLabel = stringResource(Res.string.compose_player_outline_color),
        noSubtitleLinesFoundLabel = stringResource(Res.string.compose_player_no_subtitle_lines_found),
        resetDefaultsLabel = stringResource(Res.string.compose_player_reset_defaults),
        subtitleTracksTabLabel = stringResource(Res.string.player_subs_tab_tracks),
        subtitleTimingTabLabel = stringResource(Res.string.player_subs_tab_timing),
        subtitlePreviewText = stringResource(Res.string.player_subs_preview_text),
        customSubtitleStyleHint = stringResource(Res.string.player_subs_custom_style_hint),
        customSubtitleStyleOffHint = stringResource(Res.string.player_subs_custom_style_off_hint),
        subtitlePositionLabel = stringResource(Res.string.player_subs_position),
        subtitleDelayHint = stringResource(Res.string.player_subs_delay_hint),
        autoSyncHint = stringResource(Res.string.player_subs_auto_sync_hint),
        searchingSubtitlesLabel = stringResource(Res.string.player_subs_searching),
        searchAddonSubtitlesLabel = stringResource(Res.string.player_subs_search_addons),
        onLabel = stringResource(Res.string.compose_action_on),
        offLabel = stringResource(Res.string.compose_action_off),
        themeAccentColor = themeColors.accent.toCssColorString(),
        themeAccentGradientColors = MaterialTheme.themePalette.accentGradient
            .takeIf { it.size > 1 }
            .orEmpty()
            .map { it.toCssColorString() },
        themeAccentStrongColor = themeColors.accentStrong.toCssColorString(),
        themeOnAccentColor = themeColors.onAccent.toCssColorString(),
        themeFocusColor = themeColors.focusRing.toCssColorString(),
        themeSelectedSurfaceColor = themeColors.accent.copy(alpha = 0.24f).toCssColorString(),
        themeSelectedSurfaceHoverColor = themeColors.accent.copy(alpha = 0.34f).toCssColorString(),
        themeSelectedRingColor = themeColors.accent.copy(alpha = 0.35f).toCssColorString(),
        themeTimelineFillColor = themeColors.playerTimelineFill.toCssColorString(),
        themeTimelineTrackColor = themeColors.playerTimelineTrack.toCssColorString(),
        themeBufferingColor = themeColors.playerBuffering.toCssColorString(),
        themeBufferingTrackColor = themeColors.playerBuffering.copy(alpha = 0.28f).toCssColorString(),
        themeControlForegroundColor = themeColors.playerControlsForeground.toCssColorString(),
        themeSurfaceElevatedColor = themeColors.surfaceElevated.toCssColorString(),
        themeSurfaceCardColor = themeColors.surfaceCard.toCssColorString(),
        themeSurfacePopoverColor = themeColors.surfacePopover.toCssColorString(),
        themeTextPrimaryColor = themeColors.textPrimary.toCssColorString(),
        themeTextSecondaryColor = themeColors.textSecondary.toCssColorString(),
        themeTextMutedColor = themeColors.textMuted.toCssColorString(),
        themeBorderDefaultColor = themeColors.borderDefault.toCssColorString(),
        isPlaying = playbackSnapshot.isPlaying,
        isLoading = playbackSnapshot.isLoading,
        hasPlaybackStarted = hasPlaybackStarted,
        isLocked = playerControlsLocked,
        lockedOverlayVisible = lockedOverlayVisible,
        controlsVisible = controlsVisible && !playerControlsLocked,
        parentalWarnings = parentalWarnings,
        showParentalGuide = showParentalGuide,
        showSubmitIntro = isSeries &&
            playerSettingsUiState.introSubmitEnabled &&
            playerSettingsUiState.introDbApiKey.isNotBlank() &&
            !activeSubmitIntroImdbId().isNullOrBlank(),
        showVideoSettings = isIos,
        showSources = activeVideoId != null,
        showEpisodes = isSeries,
        showExternalPlayer = args.onOpenInExternalPlayer != null,
        durationMs = playbackSnapshot.durationMs,
        positionMs = displayedPositionMs,
        bufferedPositionMs = playbackSnapshot.bufferedPositionMs.coerceAtLeast(0L),
        videoWidth = playbackSnapshot.videoWidth.coerceAtLeast(0),
        videoHeight = playbackSnapshot.videoHeight.coerceAtLeast(0),
        sourceIsLoading = sourceStreamsState.isAnyLoading,
        sourceFilters = sourceFilters,
        sourceItems = sourceItems,
        episodeItems = episodeItems,
        episodeSeasons = episodeSeasons,
        episodeStreamsVisible = episodeStreamsPanelState.showStreams,
        episodeStreamsIsLoading = episodeStreamsRepoState.isAnyLoading,
        selectedEpisodeLabel = selectedEpisodeLabel,
        episodeStreamFilters = episodeStreamFilters,
        episodeStreamItems = episodeStreamItems,
        blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
        submitIntroSegmentType = submitIntroSegmentType,
        submitIntroContentKey = activeSubmitIntroContentKey(),
        submitIntroStartTime = submitIntroStartTimeStr,
        submitIntroEndTime = submitIntroEndTimeStr,
        isSubmitIntroSubmitting = isSubmitIntroSubmitting,
        submitIntroStatusMessage = submitIntroStatusMessage.orEmpty(),
        showP2pConsent = playerControlsPendingP2pSwitch != null,
        subtitleActiveTab = activeSubtitleTab.name,
        subtitleLanguageItems = playerControlSubtitleSelection.languages,
        subtitleOptionItems = playerControlSubtitleSelection.options,
        selectedSubtitleLanguageKey = playerControlSubtitleSelection.selectedLanguageKey,
        selectedSubtitleOptionId = playerControlSubtitleSelection.selectedOptionId,
        addonSubtitleItems = playerControlAddonSubtitles,
        isLoadingAddonSubtitles = isLoadingAddonSubtitles,
        selectedAddonSubtitleId = selectedAddonSubtitleId.orEmpty(),
        useCustomSubtitles = useCustomSubtitles,
        customSubtitleStylingEnabled = !playerSettingsUiState.useLibass,
        subtitleStyle = subtitleStyle,
        subtitleDelayMs = subtitleDelayMs,
        hasSelectedAddonSubtitle = selectedAddonSubtitle != null,
        subtitleAutoSyncCapturedPositionMs = subtitleAutoSyncState.capturedPositionMs ?: -1L,
        subtitleAutoSyncCues = playerControlAutoSyncCues,
        subtitleAutoSyncIsLoading = subtitleAutoSyncState.isLoading,
        subtitleAutoSyncErrorMessage = subtitleAutoSyncState.errorMessage.orEmpty(),
        closeModalsToken = playerControlsCloseModalsToken,
        submitIntroSuccessToken = playerControlsSubmitIntroSuccessToken,
        notificationMessage = playerNotificationMessage,
        notificationToken = playerNotificationToken,
        showOpeningOverlay = openingOverlayWanted,
        openingArtwork = background ?: poster,
        openingLogo = logo,
        openingTitle = title,
        openingMessage = if (playerSettingsUiState.showPlayerLoadingStatus) {
            p2pInitialLoadingMessage ?: playerLoadingStatusMessage(
                showStatus = true,
                controllerReady = playerController != null,
                buffering = playbackSnapshot.isLoading,
            )
        } else null,
        openingProgress = p2pInitialLoadingProgress,
        skipPromptVisible = nativeSkipInterval != null && !playerControlsLocked,
        skipPromptLabel = if (nativeSkipAction?.skipsToPostCredits == true) {
            stringResource(Res.string.player_skip_to_post_credits)
        } else {
            skipPromptLabel(nativeSkipInterval?.type)
        },
        skipPromptStartMs = ((nativeSkipInterval?.startTime ?: 0.0) * 1000).toLong().coerceAtLeast(0L),
        skipPromptEndMs = nativeSkipAction?.targetMs?.coerceAtLeast(0L) ?: 0L,
        skipSegments = skipIntervals.toPlayerControlSkipSegments(),
        skipPromptDismissed = skipIntervalDismissed,
        nextEpisodeVisible = nextEpisodeForControls != null && !playerControlsLocked,
        nextEpisodeHeaderLabel = stringResource(Res.string.player_next_episode),
        nextEpisodeTitle = nextEpisodeForControls?.let {
            stringResource(
                Res.string.compose_player_episode_title_format,
                it.season,
                it.episode,
                it.title,
            )
        }.orEmpty(),
        nextEpisodeThumbnail = nextEpisodeForControls?.thumbnail.orEmpty(),
        nextEpisodeThumbnailBlurred = metaScreenSettingsUiState.blurUnwatchedEpisodes && nextEpisodeInfo?.isWatched == false,
        nextEpisodeStatus = nextEpisodeStatus,
        nextEpisodeActionLabel = if (nextEpisodeForControls?.hasAired == true) {
            stringResource(Res.string.detail_btn_play)
        } else {
            stringResource(Res.string.player_next_episode_unaired)
        },
        nextEpisodePlayable = nextEpisodeInfo?.hasAired == true,
        showAutoToggles = isSeries,
        autoSkipIntroEnabled = playerSettingsUiState.autoSkipIntroActive,
        autoNextEpisodeEnabled = playerSettingsUiState.streamAutoPlayNextEpisodeEnabled,
        autoSkipIntroLabel = stringResource(Res.string.player_auto_skip_intro_toggle),
        autoNextEpisodeLabel = stringResource(Res.string.player_auto_next_episode_toggle),
    )
    val gestureCallbacks = rememberSurfaceGestureCallbacks()
    val playbackGesturesEnabled = !isDesktop && !isInPip && initialLoadCompleted && errorMessage == null
    val enableSurfaceGestures = !isDesktop && !isInPip
    val localDropUnsupported = stringResource(Res.string.player_local_subtitle_unsupported)
    val localDropUnreadable = stringResource(Res.string.player_local_subtitle_unreadable)
    val localDropOversized = stringResource(Res.string.player_local_subtitle_oversized)
    val localDropMultiple = stringResource(Res.string.player_local_subtitle_multiple_files)
    val localDropNotReady = stringResource(Res.string.player_local_subtitle_player_not_ready)
    val onLocalSubtitleDropResult: (LocalSubtitleFileResult) -> Unit = { result ->
        when (result) {
            is LocalSubtitleFileResult.Selected -> {
                if (!selectUserLocalSubtitleFile(result)) {
                    NuvioToastController.show(localDropNotReady)
                }
            }
            is LocalSubtitleFileResult.Rejected -> {
                NuvioToastController.show(
                    when (result.reason) {
                        LocalSubtitleFileError.UNSUPPORTED_FORMAT -> localDropUnsupported
                        LocalSubtitleFileError.UNREADABLE -> localDropUnreadable
                        LocalSubtitleFileError.TOO_LARGE -> localDropOversized
                        LocalSubtitleFileError.MULTIPLE_FILES -> localDropMultiple
                        LocalSubtitleFileError.PICKER_FAILED -> localDropUnreadable
                    },
                )
            }
            LocalSubtitleFileResult.Cancelled -> Unit
        }
    }

    BindRemotePlayback(playerControlsState)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .localSubtitleDropTarget(
                enabled = playerController != null && !isChoosingLocalSubtitle,
                onResult = onLocalSubtitleDropResult,
            )
            .onSizeChanged { layoutSize = it }
            .then(
                if (enableSurfaceGestures) {
                    Modifier
                        .playerSurfaceTapGestures(
                            layoutSize = layoutSize,
                            playbackGesturesEnabled = playbackGesturesEnabled,
                            playerControlsLockedState = gestureCallbacks.playerControlsLocked,
                            onSurfaceTap = gestureCallbacks.onSurfaceTap,
                            onSurfaceDoubleTap = gestureCallbacks.onSurfaceDoubleTap,
                            activateHoldToSpeedState = gestureCallbacks.activateHoldToSpeed,
                            deactivateHoldToSpeedState = gestureCallbacks.deactivateHoldToSpeed,
                            revealLockedOverlayState = gestureCallbacks.revealLockedOverlay,
                        )
                        .playerSurfaceDragGestures(
                            gestureController = gestureController,
                            layoutSize = layoutSize,
                            playbackGesturesEnabled = playbackGesturesEnabled,
                            sideGestureSystemEdgeExclusionPx = sideGestureSystemEdgeExclusionPx,
                            playerControlsLockedState = gestureCallbacks.playerControlsLocked,
                            touchGesturesEnabledState = gestureCallbacks.touchGesturesEnabled,
                            isHoldToSpeedGestureActiveState = gestureCallbacks.isHoldToSpeedGestureActive,
                            currentPositionMsState = gestureCallbacks.currentPositionMs,
                            currentDurationMsState = gestureCallbacks.currentDurationMs,
                            deactivateHoldToSpeedState = gestureCallbacks.deactivateHoldToSpeed,
                            showHorizontalSeekPreviewState = gestureCallbacks.showHorizontalSeekPreview,
                            showBrightnessFeedbackState = gestureCallbacks.showBrightnessFeedback,
                            showVolumeFeedbackState = gestureCallbacks.showVolumeFeedback,
                            clearLiveGestureFeedbackState = gestureCallbacks.clearLiveGestureFeedback,
                            revealLockedOverlayState = gestureCallbacks.revealLockedOverlay,
                            commitHorizontalSeekState = gestureCallbacks.commitHorizontalSeek,
                        )
                } else {
                    Modifier
                }
            ),
    ) {
        if (renderPlayerSurface) {
            val surfaceSource = currentPlayerSurfaceSource
            val sourceAvailable = surfaceSource != null
            PlatformPlayerSurface(
                sourceUrl = surfaceSource?.sourceUrl.orEmpty(),
                sourceAvailable = sourceAvailable,
                sourceAudioUrl = surfaceSource?.sourceAudioUrl,
                sourceHeaders = surfaceSource?.sourceHeaders.orEmpty(),
                sourceResponseHeaders = surfaceSource?.sourceResponseHeaders.orEmpty(),
                externalSubtitles = surfaceSource?.externalSubtitles.orEmpty(),
                streamType = surfaceSource?.streamType,
                modifier = Modifier.fillMaxSize(),
                playWhenReady = shouldPlay && sourceAvailable,
                initialPositionMs = surfaceSource?.initialPositionMs,
                initialPositionRequestKey = surfaceSource?.initialPositionRequestKey,
                resizeMode = resizeMode,
                playerControlsState = playerControlsState,
                onPlayerControlsAction = { action -> handlePlayerControlsAction(action) },
                onPlayerControlsEvent = { type, value -> handlePlayerControlsEvent(type, value) },
                onPlayerControlsScrubChange = { positionMs ->
                    handlePlayerControlsScrubChange(positionMs)
                    true
                },
                onPlayerControlsScrubFinished = { positionMs ->
                    handlePlayerControlsScrubFinished(positionMs)
                    true
                },
                onInitialPositionHandled = { key, handled ->
                    if (key == currentInitialPositionRequestKey()) {
                        initialSeekApplied = handled
                    }
                },
                onControllerReady = { controller ->
                    val currentSurface = !isP2pPlaybackActive || surfaceSource?.sourceUrl == p2pResolvedSourceUrl
                    playerController = controller.takeIf { sourceAvailable && currentSurface }
                    playerLifecycleController = controller
                    playerControllerSourceUrl = surfaceSource?.sourceUrl.takeIf { currentSurface }
                },
                onSnapshot = { snapshot ->
                    if (isP2pPlaybackActive && (p2pResolvedSourceUrl == null || surfaceSource?.sourceUrl != p2pResolvedSourceUrl)) {
                        return@PlatformPlayerSurface
                    }
                    if (!updatePlaybackSnapshot(snapshot)) return@PlatformPlayerSurface
                    refreshAudioTracksIfChanged()
                    if (!playbackSnapshot.isLoading) initialLoadCompleted = true
                    if (playbackSnapshot.isEnded) {
                        shouldPlay = false
                        controlsVisible = !playerControlsLocked
                    }
                },
                onError = { message ->
                    if (isP2pPlaybackActive && (p2pRecoveryInProgress || p2pResolvedSourceUrl == null || surfaceSource?.sourceUrl != p2pResolvedSourceUrl)) {
                        return@PlatformPlayerSurface
                    }
                    if (message != null && tryRefreshCredentialedSourceAfterError(message)) {
                        return@PlatformPlayerSurface
                    }
                    errorMessage = message
                    if (message != null) {
                        scrubbingPositionMs = null
                        controlsVisible = !playerControlsLocked
                        removeFailedStreamFromCache()
                    }
                },
                onLocalSubtitleDrop = if (playerController != null && !isChoosingLocalSubtitle) {
                    onLocalSubtitleDropResult
                } else {
                    null
                },
            )
        }

        AnimatedVisibility(
            visible = pauseMetadataEligible(
                enabled = playerSettingsUiState.pauseOverlayEnabled,
                hasPlaybackStarted = hasPlaybackStarted,
                snapshot = playbackSnapshot,
                hasError = errorMessage != null,
            ) && pausedOverlayVisible && !controlsVisible && !playerControlsLocked && !isInPip,
            enter = fadeIn(animationSpec = tween(durationMillis = 220)),
            exit = fadeOut(animationSpec = tween(durationMillis = 180)),
        ) {
            PauseMetadataOverlay(
                title = title,
                logo = logo,
                isEpisode = isEpisode,
                seasonNumber = activeSeasonNumber,
                episodeNumber = activeEpisodeNumber,
                episodeTitle = activeEpisodeTitle,
                pauseDescription = activePauseDescription ?: activeStreamSubtitle,
                providerName = activeProviderName,
                metrics = metrics,
                horizontalSafePadding = horizontalSafePadding,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (!isDesktop) {
            RenderPlayerControls(displayedPositionMs = displayedPositionMs, isEpisode = isEpisode)
        }
        RenderPlaybackOverlays(
            runtime = runtime,
            isInPictureInPicture = isInPip,
            displayedPositionMs = displayedPositionMs,
            currentGestureFeedback = currentGestureFeedback,
            p2pInitialLoadingMessage = p2pInitialLoadingMessage,
            p2pInitialLoadingProgress = p2pInitialLoadingProgress,
            showP2pRebufferStats = showP2pRebufferStats,
            p2pRebufferMessage = p2pRebufferMessage,
            p2pRebufferProgress = p2pRebufferProgress,
            suppressOpeningOverlay = isDesktop && playerSurfaceSourceUrl != null,
        )
        RenderPlayerModals(displayedPositionMs = displayedPositionMs)
    }
}

@Composable
private fun p2pConnectingPhaseLabel(phase: String): String = when (phase) {
    "waiting_for_network" -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_waiting_network,
    )
    "recovering_engine" -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_reconnecting,
    )
    "add_magnet" -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_fetching_metadata,
    )
    "prepare_stream", "attach_route" -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_preparing_stream,
    )
    else -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_starting_engine,
    )
}

private fun PlayerScreenRuntime.currentInitialPositionRequestKey(): String? {
    val positionMs = activeInitialPositionMs.takeIf { it > 0L } ?: return null
    return "$activePlaybackIdentity:${activeVideoId.orEmpty()}:$positionMs"
}

@Composable
private fun PlayerScreenRuntime.playerControlToggles(): List<PlayerControlToggle> {
    val simklAuth by SimklAuthRepository.uiState.collectAsState()
    val rewatchAccount = simklAuth.accountId?.takeIf { accountId ->
        simklAuth.canTrackRewatches && simklAuth.trackRewatches && accountId > 0L &&
            !privatePlayback && (contentType ?: parentMetaType).equals("movie", ignoreCase = true) &&
            canPersistPlaybackProgress() && playbackSnapshot.durationMs > 0L &&
            !playbackSnapshot.isEnded && initialTrackingPlaybackPercent != null &&
            profileId == ProfileRepository.activeProfileId
    }
    val movieRewatchToggle = rewatchAccount?.let { accountId ->
        val choice = activePlaybackKey to accountId
        PlayerControlToggle(
            label = stringResource(Res.string.player_track_this_simkl_rewatch),
            checked = simklMovieRewatchChoice == choice,
            icon = PlayerControlIcons.Replay,
            onCheckedChange = { selected ->
                if (activePlaybackKey == choice.first && !privatePlayback &&
                    profileId == ProfileRepository.activeProfileId
                ) simklMovieRewatchChoice = choice.takeIf { selected }
            },
        )
    }
    if (!isSeries) return listOfNotNull(movieRewatchToggle)
    val autoSkipIntroLabel = stringResource(Res.string.player_auto_skip_intro_toggle)
    val autoNextEpisodeLabel = stringResource(Res.string.player_auto_next_episode_toggle)
    val onLabel = stringResource(Res.string.compose_action_on)
    val offLabel = stringResource(Res.string.compose_action_off)
    fun showToggleToast(label: String, enabled: Boolean) {
        NuvioToastController.show("$label: ${if (enabled) onLabel else offLabel}")
    }
    return listOf(
        PlayerControlToggle(
            label = autoSkipIntroLabel,
            checked = playerSettingsUiState.autoSkipIntroActive,
            icon = PlayerControlIcons.AutoSkipIntro,
            onCheckedChange = { enabled ->
                setAutoSkipIntroFromPlayer(enabled)
                showToggleToast(autoSkipIntroLabel, enabled)
            },
        ),
        PlayerControlToggle(
            label = autoNextEpisodeLabel,
            checked = playerSettingsUiState.streamAutoPlayNextEpisodeEnabled,
            icon = PlayerControlIcons.AutoNextEpisode,
            onCheckedChange = { enabled ->
                setAutoNextEpisodeFromPlayer(enabled)
                showToggleToast(autoNextEpisodeLabel, enabled)
            },
        ),
    )
}

@Composable
private fun PlayerScreenRuntime.RenderPlayerControls(displayedPositionMs: Long, isEpisode: Boolean) {
    val isInPip = rememberIsInPictureInPicture()
    val controlToggles = playerControlToggles()
    val remoteConnected = DesktopRemote.connected.collectAsState().value
    val tvRemoteConnected = StarlitTvPlayback.connected.collectAsState().value
    val handoffSentText = stringResource(Res.string.remote_handoff_sent)
    val handoffUnavailableText = stringResource(Res.string.remote_handoff_unavailable)
    var showPlaybackDiagnostics by remember(activePlaybackKey) { mutableStateOf(false) }
    val showCastHelp = remember { mutableStateOf(false) }
    AnimatedVisibility(
        visible = (controlsVisible || showParentalGuide) && !playerControlsLocked && !isInPip,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        PlayerControlsShell(
            title = title,
            streamTitle = activeStreamTitle,
            providerName = activeProviderName,
            seasonNumber = activeSeasonNumber,
            episodeNumber = activeEpisodeNumber,
            episodeTitle = activeEpisodeTitle,
            playbackSnapshot = playbackSnapshot,
            displayedPositionMs = displayedPositionMs,
            metrics = metrics,
            resizeMode = resizeMode,
            isLocked = playerControlsLocked,
            useLegacyLayout = playerSettingsUiState.useLegacyPlayerLayout,
            showRemainingTime = showRemainingTime,
            onRuntimeClick = { showRemainingTime = !showRemainingTime },
            releaseInfo = metaUiState.meta?.takeIf { it.id == parentMetaId }?.releaseInfo,
            showMetadata = hasPlaybackStarted,
            skipSegments = skipIntervals.toPlayerControlSkipSegments(),
            subtitlesActive = selectedSubtitleIndex >= 0 || selectedAddonSubtitleId != null,
            onControlsFocusChanged = { controlsHoldFocus = it },
            onNextEpisodeClick = if (nextEpisodeInfo?.hasAired == true && !nextEpisodeAutoPlaySearching && nextEpisodeAutoPlayCountdown == null) {
                {
                    playNextEpisode()
                }
            } else null,
            onInteraction = { controlsActivityTick += 1 },
            showPlaybackControls = controlsVisible,
            onLockToggle = {
                if (playerControlsLocked) unlockPlayerControls() else lockPlayerControls()
            },
            onBack = { requestBack() },
            onTogglePlayback = { togglePlayback() },
            onSeekBack = { seekBy(playerSettingsUiState.seekOffsetMs(PlayerSeekStep.SHORT, forward = false)) },
            onSeekForward = { seekBy(playerSettingsUiState.seekOffsetMs(PlayerSeekStep.SHORT, forward = true)) },
            shortSeekSeconds = playerSettingsUiState.shortSeekSeconds,
            onResizeModeClick = { cycleResizeMode() },
            onSpeedClick = { cyclePlaybackSpeed() },
            onSubtitleClick = {
                refreshTracks()
                showSubtitleModal = true
            },
            onAudioClick = {
                refreshTracks()
                showAudioModal = true
            },
            onVideoSettingsClick = if (isIos) {
                {
                    showVideoSettingsModal = true
                    controlsVisible = true
                }
            } else {
                null
            },
            onSourcesClick = if (activeVideoId != null) { { openSourcesPanel() } } else null,
            onEpisodesClick = if (isSeries) { { openEpisodesPanel() } } else null,
            onOpenInExternalPlayer = args.onOpenInExternalPlayer?.takeIf { !privatePlayback }?.let { openExternal ->
                {
                    val loadedSubtitles = addonSubtitles
                        .takeIf { it.isNotEmpty() }
                        ?.map { sub ->
                            SubtitleInput(
                                url = sub.url,
                                name = buildString {
                                    if (!sub.addonName.isNullOrBlank()) append("[${sub.addonName}] ")
                                    append(sub.display)
                                },
                                lang = sub.language,
                            )
                        }
                    PlayerStreamsRepository.pauseSearchForPlayback()
                    openExternal(
                        ExternalPlayerPlaybackRequest(
                            sourceUrl = activeSourceUrl,
                            title = title,
                            streamTitle = activeStreamTitle,
                            sourceHeaders = activeSourceHeaders,
                            resumePositionMs = playbackSnapshot.positionMs,
                            durationMs = playbackSnapshot.durationMs.takeIf { it > 0L },
                            playbackSession = playbackSession,
                            subtitles = loadedSubtitles,
                            season = activeSeasonNumber,
                            episode = activeEpisodeNumber,
                            episodeTitle = activeEpisodeTitle,
                        ),
                    )
                }
            },
            onSubmitIntroClick = if (
                isSeries &&
                playerSettingsUiState.introSubmitEnabled &&
                playerSettingsUiState.introDbApiKey.isNotBlank()
            ) {
                { showSubmitIntroModal = true }
            } else {
                null
            },
            onHandoffClick = if (!privatePlayback && !isDesktop && !isIos &&
                (remoteConnected || tvRemoteConnected) &&
                !activeVideoId.isNullOrBlank() && contentType in setOf("movie", "series")) {
                {
                    val request = RemotePlaybackHandoff(
                        contentType = contentType.orEmpty(),
                        videoId = activeVideoId.orEmpty(),
                        parentMetaId = parentMetaId,
                        title = title,
                        profileId = ProfileRepository.activeProfileId,
                        season = activeSeasonNumber,
                        episode = activeEpisodeNumber,
                        resumePositionMs = playbackSnapshot.positionMs.coerceIn(0L, 43_200_000L),
                    )
                    val sent = StarlitRemoteHandoff.request(request)
                    if (!sent) NuvioToastController.show(handoffUnavailableText)
                }
            } else null,
            onDiagnosticsClick = { showPlaybackDiagnostics = true },
            onCastInfoClick = if (!isDesktop && !isIos) {
                { showCastHelp.value = true }
            } else null,
            controlToggles = controlToggles,
            parentalWarnings = parentalWarnings,
            showParentalGuide = showParentalGuide,
            onParentalGuideAnimationComplete = { showParentalGuide = false },
            onScrubChange = { positionMs ->
                isScrubbingTimeline = true
                scrubbingPositionMs = positionMs
            },
            onScrubFinished = { positionMs ->
                finishTimelineScrub(positionMs)
                playerController?.seekTo(positionMs)
                scheduleProgressSyncAfterSeek()
            },
            horizontalSafePadding = horizontalSafePadding,
            modifier = Modifier.fillMaxSize(),
        )
    }
    if (showPlaybackDiagnostics) {
        PlaybackDiagnosticsDialog(
            snapshot = playbackSnapshot,
            onDismiss = { showPlaybackDiagnostics = false },
        )
    }
    if (showCastHelp.value) {
        CastCompatibilityDialog(
            eligibility = assessCastCompatibility(
                sourceUrl = activeSourceUrl,
                sourceHeaders = activeSourceHeaders,
                isPeerToPeer = !activeTorrentInfoHash.isNullOrBlank() ||
                    activeStreamType.orEmpty().contains("torrent", ignoreCase = true),
                hasSeparateAudio = !activeSourceAudioUrl.isNullOrBlank(),
            ),
            sourceUrl = activeSourceUrl,
            resumePositionMs = playbackSnapshot.positionMs,
            onCastStarted = {
                if (playbackSnapshot.isPlaying) togglePlayback()
                showCastHelp.value = false
            },
            onDismiss = { showCastHelp.value = false },
        )
    }
}

internal fun releasePlayerBeforeNavigation(
    releasePlayer: (
        onReleased: () -> Unit,
        onReleaseFailed: (String) -> Unit,
    ) -> Unit,
    navigateBack: () -> Unit,
    onReleaseFailed: (String) -> Unit = {},
) {
    releasePlayer(navigateBack, onReleaseFailed)
}

internal fun releaseRetainedPlayerBeforeNavigation(
    controller: PlayerEngineController?,
    navigateBack: () -> Unit,
    onReleaseFailed: (String) -> Unit = {},
) {
    if (controller == null) {
        navigateBack()
    } else {
        controller.releaseBeforeNavigation(navigateBack, onReleaseFailed)
    }
}

private fun PlayerScreenRuntime.requestBack(afterExit: (() -> Unit)? = null) {
    flushWatchProgress()
    val exitingController = playerLifecycleController
    args.onBack { afterRelease, releaseFailed ->
        val releaseAttemptId = playerReleaseSurfaceRetention.begin()
        try {
            releaseRetainedPlayerBeforeNavigation(
                controller = exitingController,
                navigateBack = {
                    if (!playerReleaseSurfaceRetention.finish(releaseAttemptId)) {
                        return@releaseRetainedPlayerBeforeNavigation
                    }
                    if (playerLifecycleController === exitingController) {
                        playerLifecycleController = null
                    }
                    if (playerController === exitingController) {
                        playerController = null
                    }
                    afterRelease()
                    // The player must be released and the guarded pop completed
                    // before activating search; never navigate over an active stream.
                    afterExit?.invoke()
                },
                onReleaseFailed = { message ->
                    if (!playerReleaseSurfaceRetention.finish(releaseAttemptId)) {
                        return@releaseRetainedPlayerBeforeNavigation
                    }
                    errorMessage = message
                    releaseFailed(message)
                },
            )
        } catch (failure: Throwable) {
            playerReleaseSurfaceRetention.finish(releaseAttemptId)
            throw failure
        }
    }
}

@Composable
private fun PlayerScreenRuntime.BindRemotePlayback(state: PlayerControlsState) {
    if (!isDesktop) return
    val owner = this
    DisposableEffect(owner) {
        onDispose {
            DesktopRemote.dispatch = null
            DesktopRemote.playback = RemotePlayback()
            // Closing/replacing the player must not unpair the phone remote.
        }
    }
    val identity = remember(activePlaybackKey) { newRemotePlaybackId() }
    val episodeSources = state.episodeStreamItems.filter { it.isEnabled }
    val sourceContext = episodeStreamsPanelState.selectedEpisode?.id.orEmpty()
    fun sourceId(item: PlayerControlSourceItem) = "$sourceContext:${item.index}:${item.label.hashCode()}"
    val remoteState = RemotePlayback(
        playbackId = identity,
        title = listOf(state.title, state.episodeText).filter { it.isNotBlank() }.joinToString(" • ").take(250),
        mediaTitle = state.title.take(150),
        episodeLine = state.episodeText.take(150),
        // Only web artwork: a local add-on address would not resolve from the phone.
        poster = poster?.takeIf { it.startsWith("https://") && it.length <= 500 }.orEmpty(),
        playing = state.isPlaying,
        position = state.positionMs,
        duration = state.durationMs,
        volume = playerController?.getRemoteVolume() ?: 1f,
        volumeMax = REMOTE_MAX_VOLUME_LEVEL,
        skip = state.skipPromptVisible,
        skipIntro = state.skipPromptVisible &&
            com.nuvio.app.features.player.skip.AutoSkipSegmentType.fromSkipIntervalType(
                activeSkipInterval?.type.orEmpty(),
            ) == com.nuvio.app.features.player.skip.AutoSkipSegmentType.INTRO,
        nextEpisodeAvailable = isSeries && nextEpisodeInfo?.hasAired == true && !playerControlsLocked,
        episodes = state.episodeItems.take(2000).map { RemoteChoice(it.id, "${it.code} ${it.title}".take(150), it.isCurrent) },
        subtitles = listOf(RemoteChoice("off", "Off", isSubtitleOffSelected)) + state.subtitleOptionItems.take(500).map {
            RemoteChoice(it.id, "${it.title} • ${it.sourceLabel}".take(150), it.isSelected)
        },
        audioTracks = audioTracks.take(128).map { track ->
            RemoteChoice(
                id = remoteAudioTrackId(track.index, track.id),
                label = track.label.ifBlank {
                    track.language?.takeIf { it.isNotBlank() } ?: "${state.audioLabel} ${track.index + 1}"
                }.take(150),
                selected = if (selectedAudioIndex >= 0) track.index == selectedAudioIndex else track.isSelected,
            )
        },
        sources = episodeSources.take(500).map { RemoteChoice(sourceId(it), "${it.addonName} • ${it.label}".take(180)) },
        message = when {
            state.showP2pConsent -> "Confirm P2P streaming on the desktop before continuing."
            state.episodeStreamsIsLoading -> "Finding episode sources…"
            state.episodeStreamsVisible && episodeSources.isNotEmpty() -> "Choose an episode source below."
            state.episodeStreamsVisible -> "No episode sources found. Check the desktop's addons."
            else -> ""
        },
    )
    SideEffect {
        DesktopRemote.playback = remoteState
        DesktopRemote.dispatch = dispatch@ { command ->
            if (!command.isAllowedFor(remoteState)) return@dispatch
            val controller = playerController ?: return@dispatch
            var audioTrackSelected = false
            when (command.type) {
                "play" -> { shouldPlay = true; controller.play() }
                "pause" -> { shouldPlay = false; controller.pause() }
                "seek" -> {
                    val target = command.value.toLong().coerceIn(0, playbackSnapshot.durationMs.coerceAtLeast(0))
                    finishTimelineScrub(target)
                    controller.seekTo(target)
                    scheduleProgressSyncAfterSeek()
                }
                "seekBy" -> seekBy(command.value.toLong().coerceIn(-60_000, 60_000))
                "volume" -> controller.setRemoteVolume(command.value.toFloat().coerceIn(0f, REMOTE_MAX_VOLUME_LEVEL))
                "mute" -> controller.setMuted(controller.getRemoteVolume() > 0f)
                // Both names share one player action; skipIntro is a legacy wire alias only.
                "skipInterval", "skipIntro" -> handlePlayerControlsEvent("skipInterval", 0.0)
                "next" -> playNextEpisode()
                "previous" -> {
                    val index = state.episodeItems.indexOfFirst { it.isCurrent }
                    state.episodeItems.getOrNull(index - 1)?.let { handlePlayerControlsEvent("selectEpisode", it.index.toDouble()) }
                }
                "episode" -> state.episodeItems.firstOrNull { it.id == command.id }?.let {
                    handlePlayerControlsEvent("selectEpisode", it.index.toDouble())
                }
                "subtitle" -> {
                    if (command.id == "off") selectUserSubtitleTrack(-1)
                    else state.subtitleOptionItems.firstOrNull { it.id == command.id }?.let {
                        handlePlayerControlsEvent(if (it.kind == "addon") "selectAddonSubtitle" else "selectBuiltInSubtitleTrack", it.index.toDouble())
                    }
                }
                "audioTrack" -> audioTracks.firstOrNull {
                    remoteAudioTrackId(it.index, it.id) == command.id
                }?.let { audioTrackSelected = selectUserAudioTrack(it.index) }
                "fetchSubtitles" -> { refreshTracks(); fetchAddonSubtitlesForActiveItem() }
                "source" -> episodeSources.firstOrNull { sourceId(it) == command.id }?.let {
                    handlePlayerControlsEvent("selectEpisodeStream", it.index.toDouble())
                }
            }
            // The encrypted remote response is assembled immediately after dispatch, before
            // the next Compose frame; echo the *applied* PC level, not the prior snapshot.
            if (command.type == "volume" || command.type == "mute") {
                DesktopRemote.playback = DesktopRemote.playback.copy(volume = controller.getRemoteVolume())
            } else if (audioTrackSelected) {
                DesktopRemote.playback = DesktopRemote.playback.copy(
                    audioTracks = DesktopRemote.playback.audioTracks.map { it.copy(selected = it.id == command.id) },
                )
            }
        }
    }
}

private fun PlayerScreenRuntime.handlePlayerControlsAction(action: PlayerControlsAction): Boolean {
    playerControlsLog.d { "action=$action ${playerControlLogContext()}" }
    when (action) {
        PlayerControlsAction.ToggleChrome -> {
            if (playerControlsLocked) {
                revealLockedOverlay()
            } else {
                controlsVisible = !controlsVisible
            }
        }
        PlayerControlsAction.RevealLockedOverlay -> revealLockedOverlay()
        PlayerControlsAction.Back -> requestBack()
        PlayerControlsAction.TogglePlayback -> {
            prepareTogglePlaybackForNativeFallback()
            return false
        }
        PlayerControlsAction.KeyboardTogglePlayback -> {
            prepareTogglePlaybackForNativeFallback(revealControls = false)
            return false
        }
        PlayerControlsAction.SeekBack -> {
            prepareSeekByForNativeFallback(playerSettingsUiState.seekOffsetMs(PlayerSeekStep.SHORT, forward = false))
            return false
        }
        PlayerControlsAction.KeyboardSeekBack -> {
            prepareSeekByForNativeFallback(playerSettingsUiState.seekOffsetMs(PlayerSeekStep.SHORT, forward = false), revealControls = false)
            return false
        }
        PlayerControlsAction.SeekForward -> {
            prepareSeekByForNativeFallback(playerSettingsUiState.seekOffsetMs(PlayerSeekStep.SHORT, forward = true))
            return false
        }
        PlayerControlsAction.KeyboardSeekForward -> {
            prepareSeekByForNativeFallback(playerSettingsUiState.seekOffsetMs(PlayerSeekStep.SHORT, forward = true), revealControls = false)
            return false
        }
        PlayerControlsAction.KeyboardMediumSeekBack -> {
            prepareSeekByForNativeFallback(playerSettingsUiState.seekOffsetMs(PlayerSeekStep.MEDIUM, forward = false), revealControls = false)
            return false
        }
        PlayerControlsAction.KeyboardMediumSeekForward -> {
            prepareSeekByForNativeFallback(playerSettingsUiState.seekOffsetMs(PlayerSeekStep.MEDIUM, forward = true), revealControls = false)
            return false
        }
        PlayerControlsAction.KeyboardLongSeekBack -> {
            prepareSeekByForNativeFallback(playerSettingsUiState.seekOffsetMs(PlayerSeekStep.LONG, forward = false), revealControls = false)
            return false
        }
        PlayerControlsAction.KeyboardLongSeekForward -> {
            prepareSeekByForNativeFallback(playerSettingsUiState.seekOffsetMs(PlayerSeekStep.LONG, forward = true), revealControls = false)
            return false
        }
        PlayerControlsAction.KeyboardVolumeDown,
        PlayerControlsAction.KeyboardVolumeUp -> {
            return false
        }
        PlayerControlsAction.ResizeMode -> cycleResizeMode()
        PlayerControlsAction.Speed -> cyclePlaybackSpeed()
        PlayerControlsAction.Subtitles -> {
            refreshTracks()
            showSubtitleModal = true
        }
        PlayerControlsAction.Audio -> {
            refreshTracks()
            showAudioModal = true
        }
        PlayerControlsAction.Sources -> {
            prepareSourcesForPlayerControls()
        }
        PlayerControlsAction.Episodes -> {
            prepareEpisodesForPlayerControls()
        }
        PlayerControlsAction.OpenExternalPlayer -> openInExternalPlayer()
        PlayerControlsAction.SubmitIntro -> {
            submitIntroStatusMessage = null
        }
        PlayerControlsAction.LockToggle -> {
            if (playerControlsLocked) unlockPlayerControls() else lockPlayerControls()
        }
        PlayerControlsAction.VideoSettings -> {
            if (isIos) {
                showVideoSettingsModal = true
                controlsVisible = true
            }
        }
        PlayerControlsAction.PictureInPicture -> {
            togglePlayerPictureInPicture()
        }
        PlayerControlsAction.DoubleTapSeekBack -> {
            prepareDoubleTapSeekForNativeFallback(PlayerSeekDirection.Backward)
            return false
        }
        PlayerControlsAction.DoubleTapSeekForward -> {
            prepareDoubleTapSeekForNativeFallback(PlayerSeekDirection.Forward)
            return false
        }
    }
    return true
}

internal fun PlayerScreenRuntime.handlePlayerControlsEvent(type: String, value: Double): Boolean {
    if (type.shouldLogPlayerControlsEvent()) {
        playerControlsLog.d { "event type=$type value=$value ${playerControlLogContext()}" }
    }
    when (type) {
        "cursorActivity" -> {
            if (!playerControlsLocked) {
                controlsVisible = true
                controlsActivityTick += 1
            }
        }
        "hideChrome" -> {
            controlsVisible = false
        }
        "keepChromeVisible" -> {
            controlsVisible = true
            controlsActivityTick += 1
        }
        "setPlaybackState",
        "setPlaybackStateQuiet" -> {
            shouldPlay = value >= 0.5
            if (type == "setPlaybackState") {
                controlsVisible = true
            }
        }
        "reloadSources" -> {
            prepareSourcesForPlayerControls(forceRefresh = true)
        }
        "selectSource" -> {
            val streams = sourceStreamsState.groups.flatMap { it.streams }
            val stream = streams.getOrNull(value.toInt()) ?: return true
            if (requestP2pConsentForPlayerControls(stream = stream, episode = null)) return true
            switchToSource(stream)
            playerControlsCloseModalsToken += 1
        }
        "selectEpisode" -> {
            val episode = playerMetaVideos.getOrNull(value.toInt()) ?: return true
            playDownloadedEpisodeOrShowSources(episode)
        }
        "selectEpisodeStream" -> {
            val episode = episodeStreamsPanelState.selectedEpisode ?: return true
            val stream = episodeStreamsRepoState.groups.flatMap { it.streams }.getOrNull(value.toInt()) ?: return true
            if (requestP2pConsentForPlayerControls(stream = stream, episode = episode)) return true
            switchToEpisodeStream(stream, episode)
            playerControlsCloseModalsToken += 1
        }
        "backToEpisodes" -> {
            episodePlaybackRequest?.cancel()
            episodeStreamsPanelState = EpisodeStreamsPanelState()
            PlayerStreamsRepository.clearEpisodeStreams()
        }
        "reloadEpisodeStreams" -> {
            episodeStreamsPanelState.selectedEpisode?.let { requestEpisodeStreamsForPlayerControls(it, forceRefresh = true) }
        }
        "submitIntroSegment" -> {
            submitIntroSegmentType = when (value.toInt()) {
                1 -> "recap"
                2 -> "outro"
                else -> "intro"
            }
            submitIntroStatusMessage = null
        }
        "submitIntroStart" -> {
            val seconds = value.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            submitIntroStartTimeSec = seconds
            submitIntroStartTimeStr = formatPlayerControlsSeconds(seconds)
            submitIntroStatusMessage = null
        }
        "submitIntroEnd" -> {
            val seconds = value.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            submitIntroEndTimeSec = seconds
            submitIntroEndTimeStr = formatPlayerControlsSeconds(seconds)
            submitIntroStatusMessage = null
        }
        "submitIntroCommit" -> submitIntroFromPlayerControls()
        "skipInterval" -> {
            val interval = activeSkipInterval ?: return true
            if (interval.isLocalFingerprint() && interval !in validFingerprintIntervals()) return true
            val durationMs = playbackSnapshot.durationMs
            val action = interval.internalSkipAction(skipIntervals, durationMs) ?: return true
            val seekMs = if (durationMs > 0L) action.targetMs.coerceAtMost(durationMs - 1) else action.targetMs
            playerController?.seekTo(seekMs)
            scheduleProgressSyncAfterSeek()
            skipIntervalDismissed = true
        }
        "playNextEpisode" -> {
            if (nextEpisodeInfo?.hasAired == true) {
                playNextEpisode()
            }
        }
        // The controls send the wanted state (1 = on, 0 = off) so repeated clicks can't drift.
        "setAutoSkipIntro" -> setAutoSkipIntroFromPlayer(value != 0.0)
        "setAutoNextEpisode" -> setAutoNextEpisodeFromPlayer(value != 0.0)
        "enableP2pForPlayerControls" -> enableP2pForPlayerControls()
        "cancelP2pForPlayerControls" -> {
            playerControlsPendingP2pSwitch = null
        }
        "subtitleTab" -> {
            activeSubtitleTab = when (value.toInt()) {
                1 -> SubtitleTab.Addons
                2 -> SubtitleTab.Style
                else -> SubtitleTab.BuiltIn
            }
        }
        "selectBuiltInSubtitleTrack" -> {
            val index = value.toInt()
            val wasCustom = useCustomSubtitles
            playerControlsLog.d {
                "selectBuiltInSubtitleTrack index=$index wasCustom=$wasCustom tracks=${subtitleTracks.size} ${playerControlLogContext()}"
            }
            selectUserSubtitleTrack(index)
        }
        "selectAudioTrack" -> {
            // The controls webview sends the track id (trackIdValue); map it back
            // to the logical index that selectAudioTrack() expects (falling back to
            // treating the value as an index if no id matches).
            val requestedId = value.toInt()
            val index = audioTracks.firstOrNull { it.id == requestedId.toString() }?.index
                ?: audioTracks.firstOrNull { it.index == requestedId }?.index
                ?: return true
            playerControlsLog.d {
                "selectAudioTrack id=$requestedId index=$index tracks=${audioTracks.size} ${playerControlLogContext()}"
            }
            selectUserAudioTrack(index)
        }
        "fetchAddonSubtitles" -> fetchAddonSubtitlesForActiveItem()
        "selectAddonSubtitle" -> {
            val addon = visibleAddonSubtitles.getOrNull(value.toInt()) ?: return true
            playerControlsLog.d {
                "selectAddonSubtitle index=${value.toInt()} addonId=${addon.id} language=${addon.language} ${playerControlLogContext()}"
            }
            selectUserAddonSubtitle(addon)
        }
        "subtitleDelayDelta" -> setSubtitleDelay((subtitleDelayMs + value.toInt()).coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS))
        "subtitleDelayReset" -> setSubtitleDelay(0)
        "subtitleAutoSyncCapture" -> captureSubtitleAutoSyncTime()
        "subtitleAutoSyncReload" -> loadSubtitleAutoSyncCues(force = true)
        "subtitleAutoSyncCue" -> {
            val cue = playerControlsNearestSubtitleCues().getOrNull(value.toInt()) ?: return true
            applySubtitleAutoSyncCue(cue)
        }
        "subtitleCustomStyleToggle" -> {
            PlayerSettingsRepository.setUseLibass(!playerSettingsUiState.useLibass)
        }
        "subtitleFontSizeDelta" -> {
            PlayerSettingsRepository.setSubtitleStyle(
                subtitleStyle.copy(fontSizeSp = (subtitleStyle.fontSizeSp + value.toInt()).coerceIn(subtitleFontSizeRangeSp)),
            )
        }
        "subtitleOutlineToggle" -> {
            PlayerSettingsRepository.setSubtitleStyle(subtitleStyle.copy(outlineEnabled = !subtitleStyle.outlineEnabled))
        }
        "subtitleBoldToggle" -> {
            PlayerSettingsRepository.setSubtitleStyle(subtitleStyle.copy(bold = !subtitleStyle.bold))
        }
        "subtitleBottomOffsetDelta" -> {
            PlayerSettingsRepository.setSubtitleStyle(
                subtitleStyle.copy(bottomOffset = (subtitleStyle.bottomOffset + value.toInt()).coerceIn(0, 200)),
            )
        }
        "subtitleTextColor" -> {
            SubtitleColorSwatches.getOrNull(value.toInt())?.let { color ->
                PlayerSettingsRepository.setSubtitleStyle(subtitleStyle.copy(textColor = color.copy(alpha = subtitleStyle.textColor.alpha)))
            }
        }
        "subtitleOutlineColor" -> {
            SubtitleOutlineColorSwatches.getOrNull(value.toInt())?.let { color ->
                PlayerSettingsRepository.setSubtitleStyle(
                    subtitleStyle.copy(outlineEnabled = true, outlineColor = color),
                )
            }
        }
        "subtitleTextOpacity" -> {
            val alpha = (value.toFloat() / 100f).coerceIn(0f, 1f)
            PlayerSettingsRepository.setSubtitleStyle(subtitleStyle.copy(textColor = subtitleStyle.textColor.copy(alpha = alpha)))
        }
        "subtitleStyleReset" -> PlayerSettingsRepository.setSubtitleStyle(SubtitleStyleState.DEFAULT)
        "parentalGuideComplete" -> {
            showParentalGuide = false
        }
        else -> return false
    }
    return true
}

private fun PlayerScreenRuntime.requestP2pConsentForPlayerControls(
    stream: StreamItem,
    episode: MetaVideo?,
): Boolean {
    val shouldRequestConsent = shouldRequestP2pConsentForPlayerControls(
        isP2pStream = isP2pStream(stream),
        shouldResolveToPlayableStream = DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream),
        p2pSettingsVisible = P2pSettingsRepository.isVisible,
        p2pEnabled = P2pSettingsRepository.uiState.value.p2pEnabled,
    )
    if (!shouldRequestConsent) return false
    playerControlsPendingP2pSwitch = PendingPlayerP2pSwitch(
        stream = stream,
        episode = episode,
        isAutoPlay = false,
    )
    return true
}

internal fun shouldRequestP2pConsentForPlayerControls(
    isP2pStream: Boolean,
    shouldResolveToPlayableStream: Boolean,
    p2pSettingsVisible: Boolean,
    p2pEnabled: Boolean,
): Boolean =
    isP2pStream &&
        !shouldResolveToPlayableStream &&
        p2pSettingsVisible &&
        !p2pEnabled

private fun PlayerScreenRuntime.enableP2pForPlayerControls() {
    val pending = playerControlsPendingP2pSwitch ?: return
    playerControlsPendingP2pSwitch = null
    P2pSettingsRepository.setP2pEnabled(true)
    val episode = pending.episode
    if (episode != null) {
        switchToP2pEpisodeStream(pending.stream, episode, pending.isAutoPlay)
    } else {
        switchToP2pSourceStream(pending.stream)
    }
    playerControlsCloseModalsToken += 1
}

private fun PlayerScreenRuntime.prepareSourcesForPlayerControls(forceRefresh: Boolean = false) {
    val vid = activeVideoId
    if (vid == null) {
        return
    }
    val requestType = contentType ?: parentMetaType
    PlayerStreamsRepository.loadSources(
        type = requestType,
        videoId = vid,
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
        forceRefresh = forceRefresh,
    )
}

private fun Color.toCssColorString(): String {
    val redInt = (red * 255f).roundToInt().coerceIn(0, 255)
    val greenInt = (green * 255f).roundToInt().coerceIn(0, 255)
    val blueInt = (blue * 255f).roundToInt().coerceIn(0, 255)
    val alphaValue = alpha.coerceIn(0f, 1f)
    return "rgba($redInt, $greenInt, $blueInt, ${alphaValue.toCssAlphaString()})"
}

private fun Float.toCssAlphaString(): String {
    val rounded = (this * 1000f).roundToInt() / 1000f
    return rounded.toString().trimEnd('0').trimEnd('.').ifEmpty { "0" }
}

private fun PlayerScreenRuntime.prepareEpisodesForPlayerControls() {
    if (!isSeries) return
    if (playerMetaVideos.isEmpty()) {
        scope.launch {
            playerMetaVideos = MetaDetailsRepository.fetch(parentMetaType, parentMetaId)?.videos ?: emptyList()
        }
    }
}

private fun PlayerScreenRuntime.playDownloadedEpisodeOrShowSources(episode: MetaVideo) {
    val playbackKey = activePlaybackKey
    episodePlaybackRequest?.cancel()
    episodePlaybackRequest = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        val download = DownloadsRepository.findDownloadForPlayback(
            parentMetaId, episode.season, episode.episode, episode.id,
        )
        val localUri = download?.let { DownloadsRepository.prepareLocalFileUri(it) }
        if (activePlaybackKey != playbackKey) return@launch
        if (download != null && localUri != null) {
            switchToDownloadedEpisode(download, episode, localUri)
            playerControlsCloseModalsToken += 1
        } else {
            requestEpisodeStreamsForPlayerControls(episode)
        }
    }
}

private fun PlayerScreenRuntime.requestEpisodeStreamsForPlayerControls(
    episode: MetaVideo,
    forceRefresh: Boolean = false,
) {
    PlayerStreamsRepository.loadEpisodeStreams(
        type = contentType ?: parentMetaType,
        videoId = episode.id,
        season = episode.season,
        episode = episode.episode,
        forceRefresh = forceRefresh,
    )
    episodeStreamsPanelState = EpisodeStreamsPanelState(showStreams = true, selectedEpisode = episode)
}

private fun PlayerScreenRuntime.submitIntroFromPlayerControls() {
    if (isSubmitIntroSubmitting) return
    val imdbId = activeSubmitIntroImdbId()
    val season = activeSeasonNumber
    val episode = activeEpisodeNumber
    val start = submitIntroStartTimeSec
    val end = submitIntroEndTimeSec
    if (imdbId.isNullOrBlank() || season == null || episode == null || start == null || end == null || end <= start) {
        submitIntroStatusMessage = "Check the start and end times."
        return
    }
    isSubmitIntroSubmitting = true
    submitIntroStatusMessage = null
    scope.launch {
        val result = SkipIntroRepository.submitIntro(
            imdbId = imdbId,
            season = season,
            episode = episode,
            startSec = start,
            endSec = end,
            segmentType = submitIntroSegmentType,
        )
        isSubmitIntroSubmitting = false
        if (result) {
            submitIntroStartTimeSec = 0.0
            submitIntroEndTimeSec = 0.0
            submitIntroStartTimeStr = "00:00"
            submitIntroEndTimeStr = "00:00"
            submitIntroSegmentType = "intro"
            submitIntroStatusMessage = null
            playerControlsCloseModalsToken += 1
            playerControlsSubmitIntroSuccessToken += 1
        } else {
            submitIntroStatusMessage = "Unable to submit timestamps."
        }
    }
}

private fun PlayerScreenRuntime.activeSubmitIntroContentKey(): String {
    val imdbId = activeSubmitIntroImdbId()?.takeIf { it.isNotBlank() } ?: return ""
    return "$imdbId:$activeSeasonNumber:$activeEpisodeNumber"
}

private fun PlayerScreenRuntime.activeSubmitIntroImdbId(): String? =
    activeVideoId?.split(":")?.firstOrNull()?.takeIf { it.startsWith("tt") }
        ?: parentMetaId.takeIf { it.startsWith("tt") }
        ?: metaUiState.meta?.id?.takeIf { it.startsWith("tt") }

@Composable
private fun skipPromptLabel(type: String?): String =
    when (type?.lowercase()) {
        "intro", "op", "mixed-op" -> stringResource(Res.string.player_skip_intro)
        "movie-credits" -> stringResource(Res.string.player_skip_movie_credits)
        "outro", "ed", "mixed-ed", "credits" -> stringResource(Res.string.player_skip_outro)
        "recap" -> stringResource(Res.string.player_skip_recap)
        else -> stringResource(Res.string.player_skip)
    }

private fun formatPlayerControlsSeconds(seconds: Double): String {
    val totalSeconds = seconds
        .takeIf { it.isFinite() && it >= 0.0 }
        ?.toLong()
        ?: 0L
    val minutes = totalSeconds / 60L
    val remainder = totalSeconds % 60L
    return "${minutes.toString().padStart(2, '0')}:${remainder.toString().padStart(2, '0')}"
}

private fun PlayerScreenRuntime.handlePlayerControlsScrubChange(positionMs: Long) {
    playerControlsLog.d { "scrubChange positionMs=$positionMs ${playerControlLogContext()}" }
    isScrubbingTimeline = true
    scrubbingPositionMs = positionMs
}

private fun PlayerScreenRuntime.handlePlayerControlsScrubFinished(positionMs: Long) {
    playerControlsLog.d { "scrubFinished positionMs=$positionMs controller=${playerController != null} ${playerControlLogContext()}" }
    finishTimelineScrub(positionMs)
    playerController?.seekTo(positionMs)
    scheduleProgressSyncAfterSeek()
}

private fun PlayerScreenRuntime.playerControlLogContext(): String =
    "video=${activeVideoId ?: "none"} s=${activeSeasonNumber ?: "-"} e=${activeEpisodeNumber ?: "-"} " +
        "pos=${playbackSnapshot.positionMs} duration=${playbackSnapshot.durationMs} " +
        "speed=${playbackSnapshot.playbackSpeed} controller=${playerController != null}"

private fun String.shouldLogPlayerControlsEvent(): Boolean {
    val normalized = lowercase()
    return normalized.contains("audio") ||
        normalized.contains("subtitle") ||
        normalized.contains("speed") ||
        normalized.contains("scrub") ||
        normalized.contains("seek") ||
        normalized.contains("episode") ||
        normalized == "resize" ||
        normalized == "toggle"
}

private fun PlayerScreenRuntime.openInExternalPlayer() {
    val openExternal = args.onOpenInExternalPlayer ?: return
    val loadedSubtitles = addonSubtitles
        .takeIf { it.isNotEmpty() }
        ?.map { sub ->
            SubtitleInput(
                url = sub.url,
                name = buildString {
                    if (!sub.addonName.isNullOrBlank()) append("[${sub.addonName}] ")
                    append(sub.display)
                },
                lang = sub.language,
            )
        }
    openExternal(
        ExternalPlayerPlaybackRequest(
            sourceUrl = activeSourceUrl,
            title = title,
            streamTitle = activeStreamTitle,
            sourceHeaders = activeSourceHeaders,
            resumePositionMs = playbackSnapshot.positionMs,
            subtitles = loadedSubtitles,
        ),
    )
}

private fun PlayerScreenRuntime.buildPlayerControlFilters(
    groups: List<AddonStreamGroup> = sourceStreamsState.groups,
    allLabel: String,
    selectedFilter: String?,
): List<PlayerControlFilterItem> {
    if (groups.size <= 1) return emptyList()
    return buildList {
        add(PlayerControlFilterItem(id = "", label = allLabel, isSelected = selectedFilter == null))
        groups.distinctBy { it.addonId }.forEach { group ->
            add(
                PlayerControlFilterItem(
                    id = group.addonId,
                    label = group.addonName,
                    isSelected = selectedFilter == group.addonId,
                    isLoading = group.isLoading,
                    hasError = group.error != null,
                ),
            )
        }
    }
}

private fun PlayerScreenRuntime.buildPlayerControlEpisodeStreamFilters(
    allLabel: String,
    selectedFilter: String?,
): List<PlayerControlFilterItem> =
    buildPlayerControlFilters(
        groups = episodeStreamsRepoState.groups,
        allLabel = allLabel,
        selectedFilter = selectedFilter,
    )

@Composable
private fun PlayerScreenRuntime.buildPlayerControlSourceItems(): List<PlayerControlSourceItem> {
    val canResolveDebrid = DebridSettingsRepository.uiState.value.canResolvePlayableLinks
    val streamBadgeState = StreamBadgeSettingsRepository.uiState.value
    val showFileSizeBadges = streamBadgeState.showFileSizeBadges
    val showAddonLogo = streamBadgeState.showAddonLogo
    val badgePlacement = streamBadgeState.badgePlacement.name
    return sourceStreamsState.groups.flatMap { group ->
        group.streams.map { stream -> group.addonId to stream }
    }.mapIndexed { index, (filterId, stream) ->
        PlayerControlSourceItem(
            index = index,
            filterId = filterId,
            label = stream.streamLabel,
            subtitle = stream.streamSubtitle.orEmpty(),
            addonName = stream.addonName,
            addonLogo = stream.addonLogo.orEmpty(),
            showAddonLogo = showAddonLogo,
            isCurrent = isCurrentPlayerControlStream(stream),
            isEnabled = stream.isSelectableForPlayback(canResolveDebrid),
            badges = stream.badges.map {
                PlayerControlSourceBadgeItem(
                    name = it.name,
                    imageURL = it.imageURL,
                    tagColor = it.tagColor,
                    tagStyle = it.tagStyle,
                    borderColor = it.borderColor,
                )
            },
            formattedSize = if (showFileSizeBadges) formatStreamVideoSize(stream.behaviorHints.videoSize) else "",
            badgePlacement = badgePlacement,
        )
    }
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlEpisodeStreamItems(): List<PlayerControlSourceItem> {
    val canResolveDebrid = DebridSettingsRepository.uiState.value.canResolvePlayableLinks
    val streamBadgeState = StreamBadgeSettingsRepository.uiState.value
    val showFileSizeBadges = streamBadgeState.showFileSizeBadges
    val showAddonLogo = streamBadgeState.showAddonLogo
    val badgePlacement = streamBadgeState.badgePlacement.name
    return episodeStreamsRepoState.groups.flatMap { group ->
        group.streams.map { stream -> group.addonId to stream }
    }.mapIndexed { index, (filterId, stream) ->
        PlayerControlSourceItem(
            index = index,
            filterId = filterId,
            label = stream.streamLabel,
            subtitle = stream.streamSubtitle.orEmpty(),
            addonName = stream.addonName,
            addonLogo = stream.addonLogo.orEmpty(),
            showAddonLogo = showAddonLogo,
            isCurrent = false,
            isEnabled = stream.isSelectableForPlayback(canResolveDebrid),
            badges = stream.badges.map {
                PlayerControlSourceBadgeItem(
                    name = it.name,
                    imageURL = it.imageURL,
                    tagColor = it.tagColor,
                    tagStyle = it.tagStyle,
                    borderColor = it.borderColor,
                )
            },
            formattedSize = if (showFileSizeBadges) formatStreamVideoSize(stream.behaviorHints.videoSize) else "",
            badgePlacement = badgePlacement,
        )
    }
}

@Composable
private fun formatStreamVideoSize(bytes: Long?): String {
    if (bytes == null || bytes <= 0L) return ""
    val gib = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    val sizeLabel = if (gib >= 1.0) {
        val roundedGiB = kotlin.math.round(gib * 10.0) / 10.0
        "$roundedGiB ${localizedByteUnit("GB")}"
    } else {
        val mib = bytes.toDouble() / (1024.0 * 1024.0)
        "${kotlin.math.round(mib).toInt()} ${localizedByteUnit("MB")}"
    }
    return stringResource(Res.string.streams_size, sizeLabel)
}

private fun PlayerScreenRuntime.isCurrentPlayerControlStream(stream: StreamItem): Boolean {
    val activeKey = activeSourceIdentityKey
    val streamKey = stream.playerSourceIdentityKey()
    if (activeKey != null) {
        return streamKey == activeKey
    }
    val directUrl = stream.playableDirectUrl
    if (directUrl != null && directUrl == activeSourceUrl) return true
    val infoHash = stream.p2pInfoHash
    if (infoHash != null && infoHash == activeTorrentInfoHash) return true
    return false
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlAddonSubtitleItems(): List<PlayerControlAddonSubtitleItem> =
    visibleAddonSubtitles.mapIndexed { index, subtitle ->
        PlayerControlAddonSubtitleItem(
            index = index,
            id = subtitle.id,
            display = subtitle.display,
            language = subtitle.language,
            languageLabel = languageLabelForCode(subtitle.language),
            addonName = subtitle.addonName.orEmpty(),
            isSelected = subtitle.id == selectedAddonSubtitleId || subtitle.url == selectedAddonSubtitleId,
        )
    }

private data class PlayerControlSubtitleSelection(
    val languages: List<PlayerControlSubtitleLanguageItem>,
    val options: List<PlayerControlSubtitleOptionItem>,
    val selectedLanguageKey: String,
    val selectedOptionId: String,
)

@Composable
private fun PlayerScreenRuntime.buildPlayerControlSubtitleSelection(): PlayerControlSubtitleSelection {
    val selectedAddon = selectedAddonSubtitle
    val selectedLanguageKey = selectedSubtitleLanguageKey(
        subtitleTracks = subtitleTracks,
        selectedSubtitleIndex = selectedSubtitleIndex,
        selectedAddonSubtitle = selectedAddon,
        isExplicitlyDisabled = isSubtitleOffSelected,
    )
    val selectedOptionId = selectedSubtitleOptionId(
        subtitleTracks = subtitleTracks,
        selectedSubtitleIndex = selectedSubtitleIndex,
        selectedAddonSubtitle = selectedAddon,
        isExplicitlyDisabled = isSubtitleOffSelected,
    ).orEmpty()
    val languageItems = buildSubtitleLanguageItems(
        subtitleTracks = subtitleTracks,
        addonSubtitles = visibleAddonSubtitles,
        preferredLanguage = playerSettingsUiState.preferredSubtitleLanguage,
        secondaryPreferredLanguage = playerSettingsUiState.secondaryPreferredSubtitleLanguage,
        showOnlyPreferredLanguages = subtitleStyle.showOnlyPreferredLanguages,
        selectedLanguageKey = selectedLanguageKey,
    )
    val noneLabel = stringResource(Res.string.compose_player_none)
    val unknownLabel = stringResource(Res.string.subtitle_language_unknown)
    val builtInLabel = stringResource(Res.string.compose_player_built_in)
    val addonLabel = stringResource(Res.string.addon_title)
    val forcedLabel = stringResource(Res.string.settings_playback_option_forced)
    val languages = languageItems.map { item ->
        PlayerControlSubtitleLanguageItem(
            key = item.key,
            label = when (item.key) {
                SubtitleOffLanguageKey -> noneLabel
                SubtitleUnknownLanguageKey -> unknownLabel
                else -> languageLabelForCode(item.key)
            },
            count = item.count,
            isSelected = item.key == selectedLanguageKey,
        )
    }
    val options = languageItems.flatMap { language ->
        buildSubtitleSelectionOptions(
            languageKey = language.key,
            subtitleTracks = subtitleTracks,
            addonSubtitles = visibleAddonSubtitles,
        ).map { option ->
            when (option) {
                is SubtitleSelectionOption.BuiltIn -> PlayerControlSubtitleOptionItem(
                    id = option.id,
                    languageKey = language.key,
                    kind = "builtIn",
                    index = option.track.index,
                    sourceLabel = builtInLabel,
                    title = localizedTrackDisplayName(
                        option.track.label,
                        option.track.language,
                        option.track.index,
                    ),
                    metadata = forcedLabel.takeIf { option.track.isForced }.orEmpty(),
                    isSelected = option.id == selectedOptionId,
                )

                is SubtitleSelectionOption.Addon -> {
                    val title = languageLabelForCode(option.subtitle.language)
                    PlayerControlSubtitleOptionItem(
                        id = option.id,
                        languageKey = language.key,
                        kind = "addon",
                        index = visibleAddonSubtitles.indexOf(option.subtitle).coerceAtLeast(0),
                        sourceLabel = option.subtitle.addonName ?: addonLabel,
                        title = title,
                        metadata = option.subtitle.display.takeIf {
                            it.isNotBlank() && it != title
                        }.orEmpty(),
                        isSelected = option.id == selectedOptionId,
                    )
                }
            }
        }
    }
    return PlayerControlSubtitleSelection(
        languages = languages,
        options = options,
        selectedLanguageKey = selectedLanguageKey,
        selectedOptionId = selectedOptionId,
    )
}

private fun PlayerScreenRuntime.buildPlayerControlSubtitleCueItems(): List<PlayerControlSubtitleCueItem> =
    playerControlsNearestSubtitleCues().mapIndexed { index, cue ->
        PlayerControlSubtitleCueItem(
            index = index,
            timeMs = cue.startTimeMs,
            timeLabel = formatPlayerControlsCueTimestamp(cue.startTimeMs),
            text = cue.text,
        )
    }

private fun PlayerScreenRuntime.playerControlsNearestSubtitleCues(): List<SubtitleSyncCue> {
    val capturedPositionMs = subtitleAutoSyncState.capturedPositionMs ?: return emptyList()
    return subtitleAutoSyncState.cues
        .sortedBy { abs(it.startTimeMs - capturedPositionMs) }
        .take(5)
}

private fun formatPlayerControlsCueTimestamp(timeMs: Long): String {
    val totalSeconds = (timeMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "${minutes}:${seconds.toString().padStart(2, '0')}"
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlEpisodeItems(): List<PlayerControlEpisodeItem> {
    val items = mutableListOf<PlayerControlEpisodeItem>()
    for ((index, video) in playerMetaVideos.withIndex()) {
        if (video.season == null && video.episode == null) continue
        val episodeVideoId = buildPlaybackVideoId(
            parentMetaId = parentMetaId,
            seasonNumber = video.season,
            episodeNumber = video.episode,
            fallbackVideoId = video.id,
        )
        val isWatched = watchProgressUiState.byVideoId[episodeVideoId]?.isEffectivelyCompleted == true ||
            WatchingState.isEpisodeWatched(
                watchedKeys = watchedUiState.watchedKeys,
                metaType = parentMetaType,
                metaId = parentMetaId,
                episode = video,
            )
        items.add(
            PlayerControlEpisodeItem(
                index = index,
                id = video.id,
                title = video.title,
                code = video.playerControlsEpisodeCode(),
                overview = video.overview.orEmpty(),
                thumbnail = video.thumbnail.orEmpty(),
                released = video.released
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::formatReleaseDateForDisplay)
                    .orEmpty(),
                season = video.season?.coerceAtLeast(0) ?: 0,
                episode = video.episode ?: 0,
                isCurrent = video.season == activeSeasonNumber && video.episode == activeEpisodeNumber,
                isWatched = isWatched,
            ),
        )
    }
    return items
}

@Composable
private fun PlayerScreenRuntime.buildPlayerControlSeasonItems(
    episodes: List<PlayerControlEpisodeItem>,
): List<PlayerControlSeasonItem> {
    val availableSeasons = episodes
        .map { it.season }
        .distinct()
        .let { seasons ->
            seasons.filter { it > 0 }.sorted() + seasons.filter { it == 0 }
        }
    val items = mutableListOf<PlayerControlSeasonItem>()
    for (season in availableSeasons) {
        val label = if (season == 0) {
            stringResource(Res.string.episodes_specials)
        } else {
            stringResource(Res.string.episodes_season, season)
        }
        items.add(
            PlayerControlSeasonItem(
                season = season,
                label = label,
                isSelected = activeSeasonNumber == season,
            ),
        )
    }
    return items
}

@Composable
private fun MetaVideo.playerControlsEpisodeCode(): String =
    when {
        season != null && episode != null -> stringResource(Res.string.compose_player_episode_code_full, season, episode)
        episode != null -> stringResource(Res.string.compose_player_episode_code_episode_only, episode)
        else -> ""
    }

@Composable
private fun BoxScope.RenderPlaybackOverlays(
    runtime: PlayerScreenRuntime,
    isInPictureInPicture: Boolean,
    displayedPositionMs: Long,
    currentGestureFeedback: GestureFeedbackState?,
    p2pInitialLoadingMessage: String?,
    p2pInitialLoadingProgress: Float?,
    showP2pRebufferStats: Boolean,
    p2pRebufferMessage: String?,
    p2pRebufferProgress: Float?,
    suppressOpeningOverlay: Boolean,
) {
    runtime.run {
        PlayerPlaybackOverlays(
            playerControlsLocked = playerControlsLocked,
            useLegacyLayout = isDesktop || playerSettingsUiState.useLegacyPlayerLayout,
            lockedOverlayVisible = lockedOverlayVisible,
            showRemainingTime = showRemainingTime,
            skipSegments = skipIntervals.toPlayerControlSkipSegments(),
            playbackSnapshot = playbackSnapshot,
            displayedPositionMs = displayedPositionMs,
            metrics = metrics,
            horizontalSafePadding = horizontalSafePadding,
            onUnlock = { unlockPlayerControls() },
            showOpeningOverlay = playerSettingsUiState.showLoadingOverlay &&
                !initialLoadCompleted &&
                errorMessage == null &&
                !suppressOpeningOverlay,
            backdropArtwork = background ?: poster,
            logo = logo,
            title = title,
            onBackWithProgress = { requestBack() },
            openingLoadingMessage = if (playerSettingsUiState.showPlayerLoadingStatus) {
                p2pInitialLoadingMessage ?: playerLoadingStatusMessage(
                    showStatus = true,
                    controllerReady = playerController != null,
                    buffering = playbackSnapshot.isLoading,
                )
            } else null,
            p2pInitialLoadingProgress = p2pInitialLoadingProgress,
            showP2pRebufferStats = showP2pRebufferStats,
            p2pRebufferMessage = p2pRebufferMessage,
            p2pRebufferProgress = p2pRebufferProgress,
            currentGestureFeedback = currentGestureFeedback,
            renderedGestureFeedback = renderedGestureFeedback,
            initialLoadCompleted = initialLoadCompleted,
            pausedOverlayVisible = pausedOverlayVisible,
            activeSkipInterval = activeSkipInterval.takeUnless { isDesktop },
            skipsToPostCredits = activeSkipInterval?.internalSkipAction(skipIntervals, playbackSnapshot.durationMs)?.skipsToPostCredits == true,
            skipIntervalDismissed = skipIntervalDismissed,
            controlsVisible = controlsVisible,
            onSkipInterval = { interval ->
                if (interval.isLocalFingerprint() && interval !in validFingerprintIntervals()) return@PlayerPlaybackOverlays
                val durationMs = playbackSnapshot.durationMs
                val rawMs = interval.internalSkipAction(skipIntervals, durationMs)?.targetMs ?: return@PlayerPlaybackOverlays
                val seekMs = if (durationMs > 0L) rawMs.coerceAtMost(durationMs - 1) else rawMs
                playerController?.seekTo(seekMs)
                scheduleProgressSyncAfterSeek()
                skipIntervalDismissed = true
            },
            onDismissSkipInterval = { skipIntervalDismissed = true },
            sliderEdgePadding = sliderEdgePadding,
            overlayBottomPadding = overlayBottomPadding,
            isSeries = isSeries && !isDesktop,
            nextEpisodeInfo = nextEpisodeInfo,
            showNextEpisodeCard = showNextEpisodeCard && !isDesktop,
            nextEpisodeAutoPlaySearching = nextEpisodeAutoPlaySearching,
            nextEpisodeAutoPlaySourceName = nextEpisodeAutoPlaySourceName,
            nextEpisodeAutoPlayCountdown = nextEpisodeAutoPlayCountdown,
            blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
            onPlayNextEpisode = {
                playNextEpisode()
            },
            onDismissNextEpisode = {
                cancelNextEpisodeAutoPlay()
                nextEpisodeCardDismissed = true
                showNextEpisodeCard = false
            },
            errorMessage = errorMessage,
            onDismissError = { requestBack() },
        )
        if (!playerControlsLocked && !isInPictureInPicture && args.onFindNextTitle != null) {
            val matchingMeta = playerMeta?.takeIf { it.id == parentMetaId }
                ?: metaUiState.meta?.takeIf { it.id == parentMetaId }
            PlayerWatchOrderSuggestion(
                meta = matchingMeta,
                eligible = shouldOfferFranchiseContinuation(
                    hasEnded = playbackSnapshot.isEnded && !playerReleaseSurfaceRetention.inFlight,
                    hasPlaybackError = errorMessage != null,
                    hasNextEpisode = nextEpisodeInfo != null,
                    isSeries = isSeries,
                    currentEpisodeInMetadata = playerMetaVideos.any {
                        it.season == activeSeasonNumber &&
                            it.episode == activeEpisodeNumber &&
                            activeSeasonNumber != null && activeEpisodeNumber != null
                    },
                ),
                profileId = profileId,
                watchedItems = watchedUiState.items,
                bottomPadding = overlayBottomPadding,
                endPadding = sliderEdgePadding,
                onFindTitle = { title ->
                    // Existing player release/guard stays authoritative. Search
                    // activation runs only after release and guarded pop.
                    requestBack(afterExit = { args.onFindNextTitle?.invoke(title) })
                },
            )
        }
    }
}

@Composable
private fun PlayerScreenRuntime.RenderPlayerModals(displayedPositionMs: Long) {
    val localSubtitlePickerTitle = stringResource(Res.string.player_local_subtitle_choose)
    val unsupportedLocalSubtitleMessage = stringResource(Res.string.player_local_subtitle_unsupported)
    val unreadableLocalSubtitleMessage = stringResource(Res.string.player_local_subtitle_unreadable)
    val oversizedLocalSubtitleMessage = stringResource(Res.string.player_local_subtitle_oversized)
    val multipleLocalSubtitleMessage = stringResource(Res.string.player_local_subtitle_multiple_files)
    val failedLocalSubtitleMessage = stringResource(Res.string.player_local_subtitle_failed)
    val playerNotReadyMessage = stringResource(Res.string.player_local_subtitle_player_not_ready)
    PlayerScreenModalHosts(
        pendingP2pSwitch = pendingP2pSwitch,
        onPendingP2pSwitchChanged = { pendingP2pSwitch = it },
        onP2pEpisodeStreamSelected = { stream, episode, isAutoPlay ->
            switchToP2pEpisodeStream(stream, episode, isAutoPlay)
        },
        onP2pSourceStreamSelected = { stream -> switchToP2pSourceStream(stream) },
        onNextEpisodeAutoPlaySearchingChanged = { nextEpisodeAutoPlaySearching = it },
        onNextEpisodeAutoPlayCountdownChanged = { nextEpisodeAutoPlayCountdown = it },
        onNextEpisodeAutoPlaySourceNameChanged = { nextEpisodeAutoPlaySourceName = it },
        showAudioModal = showAudioModal,
        audioTracks = audioTracks,
        selectedAudioIndex = selectedAudioIndex,
        // Audio and subtitles share one panel, so choosing audio keeps it open for subtitles.
        onAudioTrackSelected = { index -> selectUserAudioTrack(index) },
        onAudioModalDismissed = { showAudioModal = false },
        showSubtitleModal = showSubtitleModal,
        subtitleTracks = subtitleTracks,
        selectedSubtitleIndex = selectedSubtitleIndex,
        isSubtitleOffSelected = isSubtitleOffSelected,
        addonSubtitles = visibleAddonSubtitles,
        selectedAddonSubtitleId = selectedAddonSubtitleId,
        isLoadingAddonSubtitles = isLoadingAddonSubtitles,
        subtitleStyle = subtitleStyle,
        showCustomAssStyleControl = playerController?.supportsCustomAssStyles == true,
        subtitleDelayMs = subtitleDelayMs,
        selectedAddonSubtitle = selectedAddonSubtitle,
        subtitleAutoSyncState = subtitleAutoSyncState,
        localSubtitleName = selectedLocalSubtitleName,
        canChooseLocalSubtitle = playerController != null && !isChoosingLocalSubtitle,
        onBuiltInSubtitleTrackSelected = { index ->
            selectUserSubtitleTrack(index)
        },
        onAddonSubtitleSelected = { addon ->
            selectUserAddonSubtitle(addon)
        },
        onChooseLocalSubtitle = {
            if (!isChoosingLocalSubtitle) {
                val requestedPlaybackKey = activePlaybackKey
                isChoosingLocalSubtitle = true
                scope.launch {
                    try {
                        val result = chooseLocalSubtitleFile(localSubtitlePickerTitle)
                        // A file chooser can outlive the stream or episode that opened it.
                        if (activePlaybackKey != requestedPlaybackKey) return@launch
                        when (result) {
                            is LocalSubtitleFileResult.Selected -> {
                                if (!selectUserLocalSubtitleFile(result)) {
                                    NuvioToastController.show(playerNotReadyMessage)
                                }
                            }
                            is LocalSubtitleFileResult.Rejected -> {
                                val message = when (result.reason) {
                                    LocalSubtitleFileError.UNSUPPORTED_FORMAT -> unsupportedLocalSubtitleMessage
                                    LocalSubtitleFileError.UNREADABLE -> unreadableLocalSubtitleMessage
                                    LocalSubtitleFileError.TOO_LARGE -> oversizedLocalSubtitleMessage
                                    LocalSubtitleFileError.MULTIPLE_FILES -> multipleLocalSubtitleMessage
                                    LocalSubtitleFileError.PICKER_FAILED -> failedLocalSubtitleMessage
                                }
                                NuvioToastController.show(message)
                            }
                            LocalSubtitleFileResult.Cancelled -> Unit
                        }
                    } finally {
                        isChoosingLocalSubtitle = false
                    }
                }
            }
        },
        onRemoveLocalSubtitle = { removeUserLocalSubtitleFile() },
        onFetchAddonSubtitles = { fetchAddonSubtitlesForActiveItem() },
        onSubtitleStyleChanged = PlayerSettingsRepository::setSubtitleStyle,
        onSubtitleDelayChanged = { delayMs -> setSubtitleDelay(delayMs) },
        onSubtitleDelayReset = { setSubtitleDelay(0) },
        onAutoSyncCapture = { captureSubtitleAutoSyncTime() },
        onAutoSyncCueSelected = { cue -> applySubtitleAutoSyncCue(cue) },
        onAutoSyncReload = { loadSubtitleAutoSyncCues(force = true) },
        onSubtitleModalDismissed = { showSubtitleModal = false },
        showVideoSettingsModal = showVideoSettingsModal,
        playerSettings = playerSettingsUiState,
        onVideoSettingsChanged = {
            playerController?.configureIosVideoOutput(PlayerSettingsRepository.uiState.value)
        },
        onVideoSettingsModalDismissed = { showVideoSettingsModal = false },
        showSourcesPanel = showSourcesPanel,
        sourceStreamsState = sourceStreamsState,
        contentTitle = title,
        activeEpisodeTitle = activeEpisodeTitle,
        activeSourceUrl = activeSourceUrl,
        activeStreamTitle = activeStreamTitle,
        onSourceFilterSelected = PlayerStreamsRepository::selectSourceFilter,
        onSourceStreamSelected = { stream -> switchToSource(stream) },
        onReloadSources = {
            val vid = activeVideoId
            if (vid != null) {
                PlayerStreamsRepository.loadSources(
                    type = contentType ?: parentMetaType,
                    videoId = vid,
                    season = activeSeasonNumber,
                    episode = activeEpisodeNumber,
                    forceRefresh = true,
                )
            }
        },
        onSourcesPanelDismissed = {
            showSourcesPanel = false
            PlayerStreamsRepository.stopSourcesLoading()
            controlsVisible = true
        },
        isSeries = isSeries,
        showEpisodesPanel = showEpisodesPanel,
        allEpisodes = playerMetaVideos,
        parentMetaType = parentMetaType,
        parentMetaId = parentMetaId,
        activeSeasonNumber = activeSeasonNumber,
        activeEpisodeNumber = activeEpisodeNumber,
        watchProgressByVideoId = watchProgressUiState.byVideoIdForContent(parentMetaId),
        watchedKeys = watchedUiState.watchedKeys,
        blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
        episodeStreamsPanelState = episodeStreamsPanelState,
        episodeStreamsRepoState = episodeStreamsRepoState,
        onEpisodeSelected = { episode -> playDownloadedEpisodeOrShowSources(episode) },
        onEpisodeStreamFilterSelected = PlayerStreamsRepository::selectEpisodeStreamsFilter,
        onEpisodeStreamSelected = { stream, episode -> switchToEpisodeStream(stream, episode) },
        onBackToEpisodes = {
            episodePlaybackRequest?.cancel()
            episodeStreamsPanelState = EpisodeStreamsPanelState()
            PlayerStreamsRepository.clearEpisodeStreams()
        },
        onReloadEpisodeStreams = {
            val episode = episodeStreamsPanelState.selectedEpisode
            if (episode != null) {
                PlayerStreamsRepository.loadEpisodeStreams(
                    type = contentType ?: parentMetaType,
                    videoId = episode.id,
                    season = episode.season,
                    episode = episode.episode,
                    forceRefresh = true,
                )
            }
        },
        onEpisodesPanelDismissed = {
            episodePlaybackRequest?.cancel()
            showEpisodesPanel = false
            episodeStreamsPanelState = EpisodeStreamsPanelState()
            PlayerStreamsRepository.clearEpisodeStreams()
            controlsVisible = true
        },
        showSubmitIntroModal = showSubmitIntroModal,
        activeVideoId = activeVideoId,
        metaUiState = metaUiState,
        displayedPositionMs = displayedPositionMs,
        submitIntroSegmentType = submitIntroSegmentType,
        onSubmitIntroSegmentTypeChanged = { submitIntroSegmentType = it },
        submitIntroStartTimeStr = submitIntroStartTimeStr,
        onSubmitIntroStartTimeChanged = { submitIntroStartTimeStr = it },
        submitIntroEndTimeStr = submitIntroEndTimeStr,
        onSubmitIntroEndTimeChanged = { submitIntroEndTimeStr = it },
        onSubmitIntroDismissed = { showSubmitIntroModal = false },
        onSubmitIntroSuccess = {
            submitIntroStartTimeSec = 0.0
            submitIntroEndTimeSec = 0.0
            submitIntroStatusMessage = null
            submitIntroStartTimeStr = "00:00"
            submitIntroEndTimeStr = "00:00"
            submitIntroSegmentType = "intro"
            showSubmitIntroModal = false
        },
    )
}
