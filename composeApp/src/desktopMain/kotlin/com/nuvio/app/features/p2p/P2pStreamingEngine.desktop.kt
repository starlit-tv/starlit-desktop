package com.nuvio.app.features.p2p

import co.touchlab.kermit.Logger
import com.nuvio.app.core.i18n.localizedP2pUnknownTorrentError
import com.nuvio.app.features.debrid.buildEpisodePattern
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val VIDEO_EXTENSIONS = setOf("mkv", "mp4", "avi", "webm", "ts", "m4v", "mov", "wmv", "flv")

actual object P2pStreamingEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var settingsWatcher: Job? = null
    private val playback = StarlitPlaybackCache()
    private val engine = DesktopP2pSession(
        backend = playback.backend,
        scope = scope,
        settings = {
            P2pSettingsRepository.ensureLoaded()
            P2pSettingsRepository.uiState.value
        },
    )
    actual val state: StateFlow<P2pStreamingState> = engine.state
    actual val cacheState: StateFlow<P2pCacheUiState> = engine.cacheState

    init {
        Runtime.getRuntime().addShutdownHook(Thread {
            settingsWatcher?.cancel()
            runCatching { runBlocking { engine.shutdown().join() } }
        }.apply { name = "starlit-engine-shutdown" })
    }

    actual suspend fun startStream(request: P2pStreamRequest): String =
        withContext(Dispatchers.IO) { engine.startStream(request) }
    internal fun isPlaybackRoute(url: String): Boolean = (state.value as? P2pStreamingState.Streaming)?.localUrl == url

    internal fun recordSeek(url: String, positionMs: Long) = engine.recordSeek(url, positionMs)

    internal fun observeSeek(url: String, buffering: Boolean, paused: Boolean, bufferedAheadMs: Long) =
        engine.observeSeek(url, buffering, paused, bufferedAheadMs)

    actual fun stopStream() { engine.stopStream() }
    actual fun shutdown() { settingsWatcher?.cancel(); engine.shutdown() }
    fun watchSettings() {
        P2pSettingsRepository.ensureLoaded()
        if (settingsWatcher != null) return
        settingsWatcher = scope.launch {
            P2pSettingsRepository.uiState
                .map { it.p2pEnabled }
                .distinctUntilChanged()
                .filter { enabled -> !enabled }
                .collect { engine.stopStream(closeEngine = true).join() }
        }
    }

    actual suspend fun clearCache(): P2pCacheClearResult = engine.whileInactive {
        withContext(Dispatchers.IO) {
            P2pCacheClearResult(reclaimedBytes = playback.clear(), remainingBytes = 0L, protectedBytes = 0L)
        }
    }
}

/** One mutex owns every backend operation, including cleanup and automatic recovery. */
internal class DesktopP2pSession(
    private val backend: DesktopTorrentBackend,
    private val scope: CoroutineScope,
    private val settings: () -> P2pSettingsUiState,
    private val environment: () -> DesktopP2pEnvironment = ::desktopP2pEnvironment,
    private val seekWatchdog: DesktopP2pSeekWatchdog = DesktopP2pSeekWatchdog(),
) {
    private val log = Logger.withTag("P2pStreamingEngine")
    private val _state = MutableStateFlow<P2pStreamingState>(P2pStreamingState.Idle)
    val state: StateFlow<P2pStreamingState> = _state.asStateFlow()
    private val _cacheState = MutableStateFlow(P2pCacheUiState(hasMeasurement = true))
    val cacheState: StateFlow<P2pCacheUiState> = _cacheState.asStateFlow()
    private val intentLock = Any()
    private val backendLock = Mutex()
    private var intent = 0L
    private var startJob: Job? = null
    private var monitorJob: Job? = null
    private var warmReadinessJob: Job? = null
    private var warmRetentionJob: Job? = null
    private var warmRetentionGeneration = 0L
    private var activeHash: String? = null
    private var activeUrl: String? = null
    private var preparedSignals: DesktopP2pRecoverySignals? = null
    @Volatile private var closing = false

    fun recordSeek(url: String, positionMs: Long) = synchronized(intentLock) {
        if ((_state.value as? P2pStreamingState.Streaming)?.localUrl == url) {
            seekWatchdog.start(url, positionMs)
        }
    }

    fun observeSeek(url: String, buffering: Boolean, paused: Boolean, bufferedAheadMs: Long) =
        synchronized(intentLock) {
            seekWatchdog.observe(url, buffering, paused, bufferedAheadMs)
        }

    fun shutdown(): Job {
        closing = true
        return stopStream(closeEngine = true)
    }

    suspend fun startStream(request: P2pStreamRequest): String = coroutineScope {
        val job = currentCoroutineContext().job
        val currentIntent = synchronized(intentLock) {
            if (closing) throw CancellationException("Torrent engine has been shut down")
            intent += 1
            seekWatchdog.clear()
            startJob?.cancel()
            monitorJob?.cancel()
            monitorJob = null
            startJob = job
            _state.value = P2pStreamingState.Connecting(request = request)
            intent
        }
        try {
            backendLock.withLock {
                ensureCurrent(currentIntent)
                try {
                    cancelWarmRetention()
                    // Preserve piece cache and peer connections on a same-hash episode switch.
                    closeActiveStream()
                    if (!activeHash.equals(request.infoHash, ignoreCase = true)) releaseTorrent()
                    val session = connectWithRetry(request, currentIntent)
                    startMonitoring(session, currentIntent)
                    session.url
                } catch (e: CancellationException) {
                    val replacement = synchronized(intentLock) {
                        if (intent != currentIntent) (_state.value as? P2pStreamingState.Connecting)?.request
                        else null
                    }
                    // A same-torrent replacement can join the native metadata
                    // lookup already in progress, keeping its peers and trackers.
                    val reusePending = preparedSignals != null &&
                        request.infoHash.equals(replacement?.infoHash, ignoreCase = true)
                    if (replacement == null || (activeHash == null && !reusePending)) {
                        withContext(NonCancellable) { stopBackend() }
                    }
                    publish(currentIntent, P2pStreamingState.Idle)
                    throw e
                } catch (e: Exception) {
                    fail(currentIntent, e)
                    throw e
                }
            }
        } finally {
            synchronized(intentLock) { if (startJob === job) startJob = null }
        }
    }

    fun stopStream(closeEngine: Boolean = false): Job {
        val stopIntent = synchronized(intentLock) {
            intent += 1
            seekWatchdog.clear()
            startJob?.cancel()
            monitorJob?.cancel()
            startJob = null
            monitorJob = null
            _state.value = P2pStreamingState.Idle
            _cacheState.value = P2pCacheUiState(hasMeasurement = true)
            intent
        }
        return scope.launch {
            backendLock.withLock {
                // A delayed stop must never kill the process belonging to a newer source.
                if (isCurrent(stopIntent)) {
                    cancelWarmRetention()
                    if (closeEngine || closing || !settings().p2pEnabled) {
                        stopBackend()
                    } else if (activeHash != null) {
                        try { closeActiveStream(); retainTorrentBriefly() }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { stopBackend(); log.w(e) { "Could not close the torrent route" } }
                    }
                }
            }
        }
    }

    suspend fun <T> whileInactive(action: suspend () -> T): T = backendLock.withLock {
        synchronized(intentLock) {
            check(_state.value !is P2pStreamingState.Connecting && _state.value !is P2pStreamingState.Streaming) {
                "Torrent cache cannot be cleared during active playback"
            }
            _cacheState.value = _cacheState.value.copy(isClearing = true)
        }
        try {
            cancelWarmRetention()
            stopBackend()
            action()
        } finally {
            _cacheState.value = P2pCacheUiState(hasMeasurement = true)
        }
    }

    private data class Session(
        val request: P2pStreamRequest,
        val hash: String,
        val url: String,
        val signals: DesktopP2pRecoverySignals,
    )

    private suspend fun closeActiveStream() {
        val url = activeUrl ?: return
        backend.closeStream(url)
        activeUrl = null
    }

    private suspend fun releaseTorrent() {
        val hash = activeHash ?: return
        activeHash = null
        try { backend.dropTorrent(hash) } catch (e: CancellationException) { throw e }
        catch (e: Exception) { backend.stop(); log.w(e) { "Stopping an unresponsive torrent engine" } }
    }

    private suspend fun stopBackend() {
        backend.stop()
        activeHash = null
        activeUrl = null
        preparedSignals = null
    }

    /** Keep peers warm for a quick episode switch, then shut down the helper. */
    private fun retainTorrentBriefly() {
        monitorRetainedEngine()
        val generation = ++warmRetentionGeneration
        warmRetentionJob = scope.launch {
            delay(WARM_TORRENT_RETENTION_MS)
            backendLock.withLock {
                if (warmRetentionGeneration == generation && _state.value is P2pStreamingState.Idle && !closing) {
                    warmReadinessJob?.cancel()
                    warmReadinessJob = null
                    try {
                        releaseTorrent()
                        stopBackend()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log.w(e) { "Could not stop the idle torrent engine" }
                    }
                }
            }
        }
    }

    private fun cancelWarmRetention() {
        warmReadinessJob?.cancel()
        warmReadinessJob = null
        warmRetentionGeneration += 1
        warmRetentionJob?.cancel()
        warmRetentionJob = null
    }

    private suspend fun connectWithRetry(
        request: P2pStreamRequest,
        currentIntent: Long,
        recovering: Boolean = false,
        recoveryPositionMs: Long? = null,
    ): Session {
        fun publishPhase(phase: String) {
            publish(currentIntent, P2pStreamingState.Connecting(
                phase = if (recovering) "recovering_engine" else phase,
                request = request,
                recoveryPositionMs = recoveryPositionMs,
            ))
        }
        repeat(2) { attempt ->
            ensureCurrent(currentIntent)
            try {
                publishPhase("starting_engine")
                val stale = needsNetworkRecovery()
                // Until prepare/add succeeds, cancellation must clean up a possibly
                // half-configured process rather than assuming the old hash is usable.
                activeHash = null
                if (recovering || attempt > 0 || stale) {
                    backend.restart(settings())
                    activeHash = null
                    activeUrl = null
                } else backend.prepare(settings())
                val signals = DesktopP2pRecoverySignals(environment())
                preparedSignals = signals
                ensureCurrent(currentIntent)
                val magnet = buildP2pMagnetUri(request.infoHash, DESKTOP_TORRENT_TRACKERS + request.trackers)
                publishPhase("add_magnet")
                val hash = awaitTorrentMetadata(magnet, !request.privatePlayback, currentIntent, signals) {
                    publishPhase("waiting_for_network")
                }
                activeHash = hash
                ensureCurrent(currentIntent)
                publishPhase("prepare_stream")
                val index = resolveFileIndex(hash, request, currentIntent, signals)
                ensureCurrent(currentIntent)
                val url = backend.getStreamUrl(magnet, index)
                activeUrl = url
                publish(currentIntent, P2pStreamingState.Streaming(
                    url, 0L, 0L, 0, 0, 0f, 0f,
                    request = request,
                    selectedFileIndex = index - 1,
                    recoveryPositionMs = recoveryPositionMs,
                ))
                return Session(request, hash, url, signals)
            } catch (e: DesktopTorrentEngineUnavailable) {
                if (attempt == 1) throw e
                log.w(e) { "Rebuilding the unresponsive torrent engine" }
                backend.stop()
                activeHash = null
                activeUrl = null
                delay(1_000L)
            }
        }
        error("Unreachable")
    }

    private suspend fun awaitTorrentMetadata(
        magnet: String,
        remember: Boolean,
        currentIntent: Long,
        signals: DesktopP2pRecoverySignals,
        onWaitingForNetwork: () -> Unit,
    ): String = coroutineScope {
        // The native add call completes only once metadata is ready. Observe the
        // network while it waits so we can cancel an obsolete lookup promptly.
        val lookup = async(start = CoroutineStart.UNDISPATCHED) { backend.addTorrent(magnet, remember) }
        while (!lookup.isCompleted) {
            withTimeoutOrNull(1_000L) { lookup.await() }?.let { return@coroutineScope it }
            ensureCurrent(currentIntent)
            if (signals.observe(environment()) != null) {
                throw DesktopTorrentEngineUnavailable("Network changed while fetching torrent metadata")
            }
            if (signals.waitingForNetwork || signals.recoveryPending) onWaitingForNetwork()
        }
        lookup.await()
    }

    private fun needsNetworkRecovery(): Boolean = preparedSignals?.let { signals ->
        signals.observe(environment()) != null || signals.recoveryPending
    } == true

    private fun monitorRetainedEngine() {
        warmReadinessJob = scope.launch {
            while (isActive) {
                delay(2_000L)
                backendLock.withLock {
                    if (closing || !settings().p2pEnabled || _state.value !is P2pStreamingState.Idle) return@withLock
                    val reason = preparedSignals?.observe(environment()) ?: return@withLock
                    try {
                        stopBackend()
                        log.i { "Stopped idle torrent engine after $reason" }
                    } catch (e: CancellationException) {
                        withContext(NonCancellable) { stopBackend() }
                        throw e
                    } catch (e: Exception) {
                        log.w(e) { "Could not stop idle torrent engine after $reason" }
                    }
                    return@launch
                }
            }
        }
    }

    private fun startMonitoring(initial: Session, currentIntent: Long) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var session = initial
            var failures = 0
            var healthySamples = 0
            var healthRecoveries = 0
            while (isActive && isCurrent(currentIntent)) {
                delay(2_000L)
                backendLock.withLock {
                    ensureCurrent(currentIntent)
                    var reason = session.signals.observe(environment())
                    if (reason == null) {
                        try {
                            val stats = backend.getTorrentStats(session.hash)
                            failures = 0
                            healthySamples += 1
                            if (healthySamples >= 10) healthRecoveries = 0
                            updateStats(currentIntent, stats)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            log.w(e) { "Torrent engine status unavailable" }
                            healthySamples = 0
                            failures += 1
                            if (failures >= 3 && !session.signals.waitingForNetwork) {
                                // Status/serialization failures do not prove the media reader is broken.
                                // A missing active hash does: /echo can still succeed in that case.
                                val torrentMissing = e is DesktopTorrentEngineUnavailable && e.httpStatusCode == 404
                                if (torrentMissing || !backend.isHealthy()) {
                                    reason = DesktopP2pRecoveryReason.EngineUnavailable
                                } else {
                                    failures = 0
                                }
                            }
                        }
                    }
                    if (reason == DesktopP2pRecoveryReason.NetworkChange) {
                        // VPN/virtual adapters can change without changing the swarm's
                        // actual route. A peer count alone is not evidence of a usable
                        // connection: dead peers can remain listed until timeout. Only
                        // preserve the HTTP reader if payload is actively arriving.
                        val swarmStillDownloading = try {
                            if (!backend.isHealthy()) false else {
                                val stats = backend.getTorrentStats(session.hash)
                                stats.peers > 0 && stats.downloadSpeed > 0
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                        if (swarmStillDownloading) {
                            log.i { "Network interfaces changed but torrent traffic continues; keeping playback" }
                            reason = null
                        }
                    }
                    val recoveryPositionMs = synchronized(intentLock) {
                        if (intent == currentIntent && !session.signals.waitingForNetwork) {
                            seekWatchdog.takeStalledPosition(session.url)
                        } else null
                    }
                    if (reason != null || recoveryPositionMs != null) {
                        try {
                            if (reason == DesktopP2pRecoveryReason.EngineUnavailable && ++healthRecoveries > 2) {
                                throw DesktopTorrentEngineUnavailable("Torrent engine could not recover. Retry this source or choose another.")
                            }
                            log.i { "Recovering torrent session after ${reason ?: "stalled seek"}" }
                            session = connectWithRetry(session.request, currentIntent, recovering = true,
                                recoveryPositionMs = recoveryPositionMs)
                            failures = 0
                            healthySamples = 0
                        } catch (e: CancellationException) {
                            // The mutex prevents this cleanup from reaching a newer process.
                            withContext(NonCancellable) { backend.stop() }
                            throw e
                        } catch (e: Exception) {
                            fail(currentIntent, e)
                            return@launch
                        }
                    }
                }
            }
        }
        synchronized(intentLock) {
            if (intent == currentIntent) {
                monitorJob = job
                job.start()
            } else {
                job.cancel()
            }
        }
    }

    private suspend fun fail(currentIntent: Long, error: Exception) {
        val stopFailure = withContext(NonCancellable) { runCatching { stopBackend() }.exceptionOrNull() }
        activeHash = null
        if (stopFailure != null) log.w(stopFailure) { "Torrent engine cleanup failed after playback error" }
        // A failed child termination must stay tracked by its backend, but it
        // cannot prevent the UI from reporting the failure to the viewer.
        publish(currentIntent, P2pStreamingState.Error(
            stopFailure?.message?.takeIf { it.isNotBlank() }
                ?: error.message ?: localizedP2pUnknownTorrentError(),
        ))
    }

    private fun updateStats(currentIntent: Long, stats: TorrServerStats) = synchronized(intentLock) {
        if (intent != currentIntent) return@synchronized
        val current = _state.value as? P2pStreamingState.Streaming ?: return@synchronized
        _state.value = current.copy(
            downloadSpeed = stats.downloadSpeed,
            uploadSpeed = stats.uploadSpeed,
            peers = stats.peers,
            seeds = stats.seeds,
            // TorrServer's preloaded_bytes is cache occupancy for the whole torrent, not
            // continuous playable bytes ahead of this episode. The player measures its
            // actual demuxer buffer separately; do not report a false file buffer here.
            bufferProgress = 0f,
            totalProgress = stats.loadedSize.fractionOf(stats.torrentSize),
            downloadedBytes = stats.loadedSize,
            verifiedBytes = stats.verifiedBytes,
            deliveredBytes = stats.deliveredBytes,
        )
        // loaded_size counts all completed torrent pieces, which can vastly exceed the
        // cache occupancy. TorrServer exposes cache Filled but not a protected subset.
        _cacheState.value = P2pCacheUiState(
            usedBytes = stats.preloadedBytes.coerceAtLeast(0L),
            protectedBytes = stats.protectedBytes.coerceAtLeast(0L),
            hasMeasurement = true,
        )
    }

    private fun isCurrent(expected: Long): Boolean = synchronized(intentLock) { intent == expected }
    private fun ensureCurrent(expected: Long) {
        if (closing || !isCurrent(expected)) throw CancellationException("A newer P2P request replaced this session")
    }
    private fun publish(expected: Long, state: P2pStreamingState) = synchronized(intentLock) {
        if (intent == expected) _state.value = state
    }

    private suspend fun resolveFileIndex(hash: String, request: P2pStreamRequest, intent: Long, signals: DesktopP2pRecoverySignals): Int {
        val requestedIdx = request.fileIdx
        val filename = request.filename
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90)
        var polls = 0
        var files: List<TorrServerFile> = emptyList()
        var metadataReady = false

        while (true) {
            ensureCurrent(intent)
            if (System.nanoTime() >= deadline) break
            if (signals.observe(environment()) != null) {
                throw DesktopTorrentEngineUnavailable("Network changed while fetching torrent metadata")
            }
            if (signals.recoveryPending) {
                publish(intent, P2pStreamingState.Connecting(phase = "waiting_for_network", request = request))
                delay(1_000L)
                continue
            }
            files = try {
                val stats = backend.getTorrentStats(hash)
                synchronized(intentLock) {
                    if (this.intent == intent) {
                        val connecting = _state.value as? P2pStreamingState.Connecting
                        if (connecting != null) _state.value = connecting.copy(
                            downloadSpeed = stats.downloadSpeed,
                            uploadSpeed = stats.uploadSpeed,
                            peers = stats.peers,
                            seeds = stats.seeds,
                        )
                    }
                }
                stats.files
            } catch (e: DesktopTorrentEngineUnavailable) {
                // Retain peer discovery across intermittent local status failures.
                if (e.httpStatusCode == 404 || !backend.isHealthy()) throw e
                log.w(e) { "Transient torrent metadata status failure; retrying" }
                delay(1_000L)
                continue
            }
            // TorrServer may expose placeholder file_stats before torrent metadata has
            // supplied the video names and sizes. Selecting from that partial list can
            // fail a healthy stream before the real episode is discoverable.
            val videos = files.filter { file ->
                file.path.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS
            }
            metadataReady = files.isNotEmpty() && videos.none { it.length <= 0L } &&
                files.none { it.path.isBlank() && it.length > 0L } &&
                (videos.isNotEmpty() || files.all { it.path.isNotBlank() })
            if (metadataReady) break
            log.d { "Waiting for torrent metadata..." }
            // Metadata often arrives in the first few hundred milliseconds on a
            // warm/local swarm. Poll briefly at 4 Hz, then back off for slow swarms.
            delay(if (++polls <= 20) 250L else 1_000L)
        }

        if (!metadataReady) {
            throw P2pStreamingException("Torrent metadata timed out after 90 seconds. Check peers or choose another source.")
        }

        val videos = files.filter {
            it.length > 0L && it.path.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS
        }
        val hint = filename?.trim()?.replace('\\', '/')?.takeIf { it.isNotBlank() }
        val matchingName = if (hint != null) {
            require(hint.split('/').none { it.isBlank() || it == "." || it == ".." }) {
                "Invalid torrent filename hint"
            }
            videos.filter { file ->
                val path = file.path.replace('\\', '/')
                if ('/' in hint) path.equals(hint, ignoreCase = true) || path.endsWith("/$hint", ignoreCase = true)
                else path.substringAfterLast('/').equals(hint, ignoreCase = true)
            }
        } else emptyList()
        if (matchingName.size == 1) return matchingName.single().id
        if (hint != null && matchingName.isEmpty() &&
            hint.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS
        ) {
            throw P2pStreamingException("The requested filename is missing in this torrent. Choose another source.")
        }

        if (request.season != null && request.episode != null) {
            val candidates = (matchingName.ifEmpty { videos }).map {
                it to matchesEpisodeFile(it.path, request.season, request.episode)
            }
            val matching = candidates.filter { it.second == true }
            if (matching.size == 1) return matching.single().first.id
            if (candidates.size == 1 && candidates.single().second == null) return candidates.single().first.id
            throw P2pStreamingException("The requested episode is missing or ambiguous in this torrent. Choose another source.")
        }

        if (hint != null) throw P2pStreamingException("The requested filename is missing or ambiguous in this torrent. Choose another source.")
        if (videos.size == 1) return videos.single().id
        if (requestedIdx != null || videos.size > 1) {
            // The provider's index refers to raw torrent metadata order. TorrServer sorts
            // paths before assigning IDs; index+1 or files[index] may select another episode.
            throw P2pStreamingException("This torrent has multiple files. Choose a source with an exact filename or episode hint.")
        }
        if (files.size == 1 && files.single().length > 0L) return files.single().id
        throw P2pStreamingException("No unambiguous playable file was found in the torrent.")
    }


    private fun Long.fractionOf(total: Long): Float =
        if (total > 0L) (toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f) else 0f

    private companion object {
        const val WARM_TORRENT_RETENTION_MS = 90_000L
    }
}

// null means a standalone video has no episode hints to contradict its source.
private fun matchesEpisodeFile(path: String, season: Int, episode: Int): Boolean? {
    val normalizedPath = path.replace('\\', '/')
    val seasons = TORRENT_SEASON_PATTERN.findAll(normalizedPath)
    if (seasons.any { match -> match.groupValues.drop(1).first { it.isNotBlank() }.toIntOrNull() != season }) {
        return false
    }
    val name = normalizedPath.substringAfterLast('/')
    if (TORRENT_SEASON_EPISODE_PATTERN.containsMatchIn(name)) {
        return buildEpisodePattern(season, episode)?.containsMatchIn(name) == true
    }
    val numbers = TORRENT_EPISODE_NUMBER_PATTERN.findAll(name).map { it.groupValues[1].toIntOrNull() }.toList()
    return if (numbers.isEmpty()) null else numbers.singleOrNull() == episode
}

private val TORRENT_SEASON_PATTERN = Regex(
    "(?<![a-z0-9])(?:season[ ._-]*(\\d+)|s(\\d+)(?=e\\d|[^a-z0-9]|$)|(\\d{1,2})x\\d+)",
    RegexOption.IGNORE_CASE,
)
private val TORRENT_SEASON_EPISODE_PATTERN = Regex("(?<![a-z0-9])(?:s\\d+e\\d+|\\d{1,2}x\\d+)(?![0-9])", RegexOption.IGNORE_CASE)
private val TORRENT_EPISODE_NUMBER_PATTERN = Regex(
    "(?<![a-z0-9])(?:(?:ep(?:isode)?|e)[ ._-]*|-[ ._-]+)(\\d+)(?![a-z0-9])",
    RegexOption.IGNORE_CASE,
)
