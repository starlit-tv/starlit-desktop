package com.nuvio.app.features.p2p

import com.nuvio.engine.NuvioEngine
import com.nuvio.engine.NuvioEngineConfig
import com.nuvio.engine.NuvioEngineException
import com.nuvio.engine.NuvioEngineRuntime
import com.nuvio.engine.NuvioStorageMode
import com.nuvio.engine.NuvioStream
import com.nuvio.engine.NuvioStreamMode
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioUploadMode
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Native adapter. The caller owns isolated state/cache directories and the backend lifetime. */
internal class StarlitEngineBackend(
    private val configurationDirectory: File,
    private val cacheDirectory: File,
    private val runtime: () -> NuvioEngineRuntime,
    private val streamMode: NuvioStreamMode = NuvioStreamMode.VERIFIED_PLAYBACK,
) : DesktopTorrentBackend {
    private val lock = Mutex()
    private var engine: NuvioEngine? = null
    private var configuration: NuvioEngineConfig? = null
    private val magnets = mutableMapOf<String, String>()
    private val streams = mutableMapOf<String, NuvioStream>()

    // Native file metadata is immutable for a given infohash. Keep only the
    // most recent list under lock. Rates, route health and progress remain live.
    private data class Catalog(val hash: String, val files: List<TorrServerFile>)
    private var catalog: Catalog? = null

    override suspend fun prepare(settings: P2pSettingsUiState): Unit = lock.withLock {
        val config = starlitEngineConfig(settings, configurationDirectory, cacheDirectory, streamMode == NuvioStreamMode.DOWNLOAD)
        if (configuration != config || !healthyLocked()) startLocked(config)
    }

    override suspend fun restart(settings: P2pSettingsUiState): Unit = lock.withLock {
        startLocked(starlitEngineConfig(settings, configurationDirectory, cacheDirectory, streamMode == NuvioStreamMode.DOWNLOAD))
    }

    private suspend fun startLocked(config: NuvioEngineConfig) {
        stopLocked()
        nativeCall {
            // Publish ownership before returning to a cancellable caller.
            withContext(NonCancellable) {
                engine = withContext(Dispatchers.IO) { runtime().create(config) }
                configuration = config
            }
        }
    }

    override suspend fun stop(): Unit = lock.withLock { stopLocked() }

    private suspend fun stopLocked() {
        val previous = engine ?: return
        // Do not release cache ownership until native worker destruction completes.
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) { previous.close() }
            engine = null
            configuration = null
            magnets.clear()
            streams.clear()
            catalog = null
        }
    }

    override suspend fun isHealthy(): Boolean = lock.withLock { healthyLocked() }

    private suspend fun healthyLocked(): Boolean {
        val current = engine ?: return false
        return try {
            current.currentStats()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun addTorrent(magnetLink: String): String = lock.withLock {
        nativeCall {
            val current = requireEngine()
            magnets[magnetLink]?.let { id ->
                try {
                    // Validate a warm torrent once and reuse that exact snapshot for selection.
                    readCatalogLocked(id)
                    return@nativeCall id
                } catch (e: NuvioEngineException) {
                    if (!e.isMissingMetadata()) throw e
                    // The native metadata table no longer owns this ready torrent.
                    if (catalog?.hash == id) catalog = null
                    magnets.entries.removeAll { it.value == id }
                    streams.entries.removeAll { it.value.torrentId == id }
                }
            }
            val id = withTimeoutOrNull(METADATA_TIMEOUT_MS) { current.addMagnet(magnetLink) }
                ?: throw DesktopTorrentEngineUnavailable("Torrent metadata is unavailable")
            catalog = null
            magnets[magnetLink] = id
            id
        }
    }

    /** Local fixtures can supply authenticated torrent metadata without contacting a public swarm. */
    internal suspend fun addTorrentData(data: ByteArray, source: String): String = lock.withLock {
        nativeCall {
            val id = withTimeoutOrNull(METADATA_TIMEOUT_MS) { requireEngine().addTorrent(data) }
                ?: throw DesktopTorrentEngineUnavailable("Torrent metadata is unavailable")
            catalog = null
            magnets[source] = id
            id
        }
    }

    override suspend fun getStreamUrl(magnetLink: String, fileIdx: Int): String = lock.withLock {
        nativeCall {
            val id = magnets[magnetLink] ?: missingTorrent()
            require(fileIdx > 0)
            // Preserve the desktop model's positive IDs; the native API uses zero-based indexes.
            val prepared = withTimeoutOrNull(STREAM_TIMEOUT_MS) {
                requireEngine().prepareStream(id, fileIndex = fileIdx - 1, mode = streamMode)
            } ?: throw DesktopTorrentEngineUnavailable("Torrent stream could not be prepared")
            streams.entries.removeAll { it.value.torrentId == id }
            streams[prepared.url] = prepared
            prepared.url
        }
    }

    override suspend fun closeStream(url: String): Unit = lock.withLock {
        val stream = streams[url] ?: return@withLock
        nativeCall {
            try {
                withTimeoutOrNull(STREAM_TIMEOUT_MS) { requireEngine().stopStream(stream.id) }
                    ?: throw DesktopTorrentEngineUnavailable("Torrent stream could not be stopped")
            } catch (e: NuvioEngineException) {
                if (e.status != STATUS_NOT_FOUND) throw e
            }
        }
        if (catalog?.hash == stream.torrentId) catalog = null
        streams.remove(url)
        Unit
    }

    override suspend fun dropTorrent(hash: String): Unit = lock.withLock {
        val current = engine ?: return@withLock
        nativeCall {
            try {
                withTimeoutOrNull(STREAM_TIMEOUT_MS) { current.removeTorrent(hash) }
                    ?: throw DesktopTorrentEngineUnavailable("Torrent stream could not be stopped")
            } catch (e: NuvioEngineException) {
                if (e.status != STATUS_NOT_FOUND) throw e
            }
        }
        if (catalog?.hash == hash) catalog = null
        magnets.entries.removeAll { it.value == hash }
        streams.entries.removeAll { it.value.torrentId == hash }
        Unit
    }

    override suspend fun getTorrentFiles(hash: String): List<TorrServerFile> = lock.withLock {
        nativeCall { filesLocked(hash) }
    }

    private suspend fun filesLocked(hash: String): List<TorrServerFile> {
        catalog?.takeIf { it.hash == hash }?.let { return it.files }
        return try {
            readCatalogLocked(hash)
        } catch (e: NuvioEngineException) {
            if (e.isMissingMetadata()) missingTorrent(e)
            throw e
        }
    }

    private suspend fun readCatalogLocked(hash: String): List<TorrServerFile> {
        val nativeFiles = requireEngine().files(hash)
        val files = buildList {
            for (file in nativeFiles) {
                if (!file.pathTruncated && file.size > 0L) {
                    add(TorrServerFile(file.index + 1, file.path, file.size))
                }
            }
        }
        catalog = Catalog(hash, files)
        return files
    }

    override suspend fun getTorrentStats(hash: String): TorrServerStats = lock.withLock {
        statsLocked(hash)
    }

    // Download inspection is optional. Do not hold the download setup lock
    // waiting for an add, stream replacement or shutdown already in progress.
    override suspend fun tryGetTorrentStats(hash: String): TorrServerStats? {
        if (!lock.tryLock()) return null
        return try {
            statsLocked(hash)
        } finally {
            lock.unlock()
        }
    }

    private suspend fun statsLocked(hash: String): TorrServerStats = nativeCall {
        val current = requireEngine()
        val files = filesLocked(hash)
        val stats = current.currentStats()
        val selected = streams.values.filter { it.torrentId == hash }.singleOrNull()
            ?.let { current.currentStreamStats(it.id) }
        TorrServerStats(
            downloadSpeed = stats.downloadRateBytesPerSecond,
            uploadSpeed = stats.uploadRateBytesPerSecond,
            peers = stats.connectedPeers,
            seeds = stats.connectedSeeds,
            preloadedBytes = stats.diskCacheUsedBytes + stats.memoryCacheUsedBytes,
            loadedSize = selected?.verifiedFileBytes ?: 0L,
            torrentSize = selected?.fileSize ?: files.sumOf { it.length },
            files = files,
            verifiedBytes = selected?.verifiedFileBytes ?: 0L,
            deliveredBytes = selected?.deliveredBytes ?: 0L,
            protectedBytes = stats.diskCacheProtectedBytes,
            knownPeers = stats.knownPeers,
            downloadingPeers = stats.downloadingPeers,
            uploadedBytes = stats.totalPayloadUploadBytes,
        )
    }

    private fun requireEngine(): NuvioEngine = engine
        ?: throw DesktopTorrentEngineUnavailable("Torrent engine is not responding")

    private fun missingTorrent(cause: Throwable? = null): Nothing =
        throw DesktopTorrentEngineUnavailable("Torrent metadata is unavailable", cause, httpStatusCode = 404)

    private fun NuvioEngineException.isMissingMetadata(): Boolean =
        status == STATUS_NOT_FOUND || status == STATUS_METADATA_NOT_READY

    private suspend fun <T> nativeCall(action: suspend () -> T): T = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: DesktopTorrentEngineUnavailable) {
        throw e
    } catch (e: NuvioEngineException) {
        throw DesktopTorrentEngineUnavailable("Torrent engine request failed", e,
            httpStatusCode = if (e.status == STATUS_NOT_FOUND) 404 else null)
    } catch (e: Exception) {
        throw DesktopTorrentEngineUnavailable("Torrent engine is not responding", e)
    } catch (e: LinkageError) {
        throw DesktopTorrentEngineUnavailable("Torrent engine library could not be loaded", e)
    }

    private companion object {
        const val STATUS_NOT_FOUND = 8
        const val STATUS_METADATA_NOT_READY = 9
        const val METADATA_TIMEOUT_MS = 90_000L
        const val STREAM_TIMEOUT_MS = 30_000L
    }
}

internal fun starlitEngineConfig(settings: P2pSettingsUiState, data: File, cache: File, download: Boolean = false): NuvioEngineConfig {
    val budget = if (download) downloadTorrentResourceBudget(settings) else null
    val disk = settings.cacheSize != P2pCacheSize.NONE
    val profile = when (settings.torrentProfile) {
        P2pTorrentProfile.SOFT -> NuvioTorrentProfile.Soft
        P2pTorrentProfile.BALANCED -> NuvioTorrentProfile.Balanced
        P2pTorrentProfile.FAST -> NuvioTorrentProfile.Fast
    }
    val memory = when (settings.torrentProfile) {
        P2pTorrentProfile.SOFT -> 128L
        P2pTorrentProfile.BALANCED -> 256L
        P2pTorrentProfile.FAST -> 512L
    } * 1024 * 1024
    return NuvioEngineConfig(
        dataDirectory = data.absoluteFile,
        cacheDirectory = cache.absoluteFile,
        memoryCacheCapacityBytes = if (disk) 64L * 1024 * 1024 else 0,
        diskCacheCapacityBytes = if (disk) budget?.cacheBytes ?: settings.cacheSize.bytes else 0L,
        storageMode = if (disk) NuvioStorageMode.Disk else NuvioStorageMode.Memory,
        memoryStorageCapacityBytes = if (!disk) budget?.cacheBytes ?: memory else memory,
        connectionLimit = budget?.connectionLimit ?: 0,
        streamInactivityTimeoutMilliseconds = 0,
        torrentProfile = profile,
        uploadMode = if (settings.enableUpload) NuvioUploadMode.Unlimited else NuvioUploadMode.Disabled,
        // DesktopP2pSession and DownloadTorrentEngines own warm-session retirement.
        warmTorrentTimeoutMilliseconds = 0,
    )
}
