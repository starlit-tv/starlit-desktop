package com.nuvio.app.features.p2p

import com.nuvio.engine.NuvioEngineRuntime
import com.nuvio.engine.NuvioStorageMode
import com.nuvio.engine.NuvioStreamMode
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioUploadMode
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

class StarlitEngineBackendTest {
    @Test fun inspectorSkipsABusyNativeBackend() = runBlocking {
        val starting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val backend = StarlitEngineBackend(File("data"), File("pieces"), {
            starting.complete(Unit)
            runBlocking { withTimeout(10_000) { release.await() } }
            error("Fixture stopped before engine creation")
        })
        val preparation = async(Dispatchers.IO) {
            assertFailsWith<DesktopTorrentEngineUnavailable> { backend.prepare(P2pSettingsUiState()) }
        }
        try {
            withTimeout(5_000) {
                starting.await()
                assertNull(backend.tryGetTorrentStats("0".repeat(40)))
            }
        } finally {
            release.complete(Unit)
            preparation.await()
        }
        Unit
    }

    @Test fun profilesAndStoragePreserveUserPreferences() {
        val data = File("state")
        val cache = File("pieces")
        for ((profile, expected) in listOf(
            P2pTorrentProfile.SOFT to NuvioTorrentProfile.Soft,
            P2pTorrentProfile.BALANCED to NuvioTorrentProfile.Balanced,
            P2pTorrentProfile.FAST to NuvioTorrentProfile.Fast,
        )) {
            val memory = starlitEngineConfig(P2pSettingsUiState(
                enableUpload = false, torrentProfile = profile, cacheSize = P2pCacheSize.NONE), data, cache)
            assertEquals(expected, memory.torrentProfile)
            assertEquals(NuvioUploadMode.Disabled, memory.uploadMode)
            assertEquals(NuvioStorageMode.Memory, memory.storageMode)
            assertEquals(0L, memory.memoryCacheCapacityBytes)
            assertEquals(0L, memory.diskCacheCapacityBytes)
            val disk = starlitEngineConfig(P2pSettingsUiState(torrentProfile = profile,
                cacheSize = P2pCacheSize.GB_5), data, cache)
            assertEquals(NuvioStorageMode.Disk, disk.storageMode)
            assertEquals(NuvioUploadMode.Unlimited, disk.uploadMode)
            assertEquals(P2pCacheSize.GB_5.bytes, disk.diskCacheCapacityBytes)
            val limited = starlitEngineConfig(P2pSettingsUiState(torrentProfile = profile,
                cacheSize = P2pCacheSize.GB_5), data, cache, download = true)
            assertEquals(downloadTorrentResourceBudget(P2pSettingsUiState(torrentProfile = profile,
                cacheSize = P2pCacheSize.GB_5)).connectionLimit, limited.connectionLimit)
            assertEquals(P2pCacheSize.GB_5.bytes / MAX_DOWNLOAD_TORRENT_ENGINES, limited.diskCacheCapacityBytes)
        }
    }

    @Test fun verifiedMemoryPlaybackServesExactRanges() = runBlocking {
        qualify(P2pCacheSize.NONE, NuvioStreamMode.VERIFIED_PLAYBACK)
    }

    @Test fun verifiedDiskDownloadServesExactRanges() = runBlocking {
        qualify(P2pCacheSize.GB_2, NuvioStreamMode.DOWNLOAD)
    }

    /** Fails if an engine update moves or renames the state which the swarm cache reads. */
    @Test fun knownTorrentOpensFromItsMagnetWithoutAMetadataPeer() = runBlocking {
        assumeTrue("Set STARLIT_ENGINE_TEST_LIBRARY for native qualification",
            !System.getenv("STARLIT_ENGINE_TEST_LIBRARY").isNullOrBlank())
        val runtime = DesktopStarlitEngine.runtime()
        val payload = ByteArray(1024 * 1024) { ((it * 17 + it / 991) and 255).toByte() }
        val root = Files.createTempDirectory("starlit-swarm-cache").toFile()
        val cache = TorrentSwarmCache(root.toPath().resolve("swarm"))
        val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
        fun session(name: String) = StarlitEngineBackend(File(root, "$name/config"), File(root, "$name/pieces"),
            { runtime }, swarmCache = cache)
        val settings = P2pSettingsUiState(enableUpload = false, cacheSize = P2pCacheSize.GB_2)
        try {
            // This fixture peer cannot send metadata, so a magnet alone would never resolve.
            LocalTorrentSeed(payload, isPrivate = false).use { seed ->
                val torrent = URI(seed.torrentUrl).toURL().openStream().use { it.readBytes() }
                val hash = seed.infoHash.joinToString("") { "%02x".format(it) }
                val magnet = buildP2pMagnetUri(hash, listOf(seed.torrentUrl.replace("fixture.torrent", "announce")))
                val first = session("first")
                try {
                    first.prepare(settings)
                    first.addTorrentData(torrent, magnet)
                    val url = first.getStreamUrl(magnet, 1)
                    assertEquals(206, readSeedRange(client, url, 0, 8191, seed).statusCode())
                    first.dropTorrent(hash)
                } finally { first.stop() }
                File(root, "first").deleteRecursively()
                assertContentEquals(BencodeDictionary.parse(torrent)?.raw("info"), cache.torrent(hash)?.info)

                val second = session("second")
                try {
                    second.prepare(settings)
                    assertEquals(hash, withTimeout(10_000) { second.addTorrent(magnet, remember = false) })
                    val file = second.getTorrentFiles(hash).single()
                    val response = readSeedRange(client, second.getStreamUrl(magnet, file.id), 0, 8191, seed)
                    assertContentEquals(payload.copyOfRange(0, 8192), response.body())
                    // Private playback may use known metadata but must not write any.
                    cache.clear()
                    second.getTorrentStats(hash)
                } finally { second.stop() }
                assertNull(cache.torrent(hash))
            }
        } finally { root.deleteRecursively() }
    }

    private suspend fun qualify(cacheSize: P2pCacheSize, mode: NuvioStreamMode) {
        val path = System.getenv("STARLIT_ENGINE_TEST_LIBRARY")
        assumeTrue("Set STARLIT_ENGINE_TEST_LIBRARY for native qualification", !path.isNullOrBlank())
        val runtime = DesktopStarlitEngine.runtime()
        assertEquals(NuvioEngineRuntime.load(File(checkNotNull(path))).version, runtime.version)
        val payload = ByteArray(4 * 1024 * 1024) { ((it * 31 + it / 997) and 255).toByte() }
        val root = Files.createTempDirectory("starlit-native-qualification").toFile()
        val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1).build()
        val backend = StarlitEngineBackend(File(root, "data"), File(root, "pieces"), { runtime }, mode)
        try {
            LocalTorrentSeed(payload).use { seed ->
                val settings = P2pSettingsUiState(enableUpload = false, cacheSize = cacheSize)
                backend.prepare(settings)
                assertTrue(backend.isHealthy())
                val unknownHash = "0".repeat(40)
                assertEquals(404, assertFailsWith<DesktopTorrentEngineUnavailable> {
                    backend.getTorrentStats(unknownHash)
                }.httpStatusCode)
                val torrent = URI(seed.torrentUrl).toURL().openStream().use { it.readBytes() }
                val hash = backend.addTorrentData(torrent, seed.torrentUrl)
                val files = backend.getTorrentFiles(hash)
                val file = files.single()
                assertSame(files, backend.getTorrentStats(hash).files)
                assertEquals(payload.size.toLong(), file.length)
                assertEquals(1, file.id)
                val url = backend.getStreamUrl(seed.torrentUrl, file.id)
                for (start in listOf(0, payload.size - 8192, 1024 * 1024, 0)) {
                    val end = start + 8191
                    val response = readSeedRange(client, url, start, end, seed)
                    assertEquals(206, response.statusCode(), seed.diagnostics())
                    assertEquals("bytes $start-$end/${payload.size}", response.headers().firstValue("Content-Range").orElse(null))
                    assertContentEquals(payload.copyOfRange(start, end + 1), response.body())
                }
                assertTrue(seed.blocksServed.get() > 0)
                val live = checkNotNull(backend.tryGetTorrentStats(hash))
                assertSame(files, live.files)
                assertEquals(file.length, live.torrentSize)
                if (mode == NuvioStreamMode.VERIFIED_PLAYBACK) {
                    val cached = readRange(client, "$url/cache", 0, 8191)
                    assertEquals(206, cached.statusCode())
                    assertContentEquals(payload.copyOfRange(0, 8192), cached.body())
                }
                backend.prepare(settings.copy(hideTorrentStats = true))
                assertEquals(206, readRange(client, url, 0, 8191).statusCode())
                backend.closeStream(url)
                val nextUrl = backend.getStreamUrl(seed.torrentUrl, file.id)
                assertNotEquals(url, nextUrl)
                assertEquals(404, readRange(client, url, 0, 8191).statusCode())
                assertEquals(404, readRange(client, "$url/cache", 0, 8191).statusCode())
                backend.dropTorrent(hash)
                assertEquals(404, assertFailsWith<DesktopTorrentEngineUnavailable> {
                    backend.getTorrentFiles(hash)
                }.httpStatusCode)
                assertEquals(404, assertFailsWith<DesktopTorrentEngineUnavailable> { backend.getTorrentStats(hash) }.httpStatusCode)
                assertEquals(404, readRange(client, nextUrl, 0, 8191).statusCode())
                seed.close()
                verifyRestoredTorrent(backend, client, payload, hash, file, nextUrl)
            }
        } finally {
            backend.stop()
            root.deleteRecursively()
        }
        assertFalse(backend.isHealthy())
    }

    private suspend fun verifyRestoredTorrent(backend: StarlitEngineBackend, client: HttpClient,
        payload: ByteArray, hash: String, file: TorrServerFile, previousUrl: String) {
        // Supply a fresh tracker and peer for the same infohash after removal.
        // Do not rely on an old tracker announcement to restore connectivity.
        LocalTorrentSeed(payload).use { seed ->
            val torrent = URI(seed.torrentUrl).toURL().openStream().use { it.readBytes() }
            val restored = backend.addTorrentData(torrent, seed.torrentUrl)
            assertEquals(hash, restored)
            val restoredFile = backend.getTorrentStats(restored).files.single()
            assertEquals(file, restoredFile)
            val url = backend.getStreamUrl(seed.torrentUrl, restoredFile.id)
            assertNotEquals(previousUrl, url)
            val response = readSeedRange(client, url, 0, 8191, seed)
            assertEquals(206, response.statusCode(), seed.diagnostics())
            assertContentEquals(payload.copyOfRange(0, 8192), response.body())
        }
    }

    private fun readSeedRange(client: HttpClient, url: String, start: Int, end: Int,
        seed: LocalTorrentSeed): HttpResponse<ByteArray> = try {
        readRange(client, url, start, end)
    } catch (error: java.io.IOException) {
        throw AssertionError("Range $start-$end failed: ${seed.diagnostics()}", error)
    }

    private fun readRange(client: HttpClient, url: String, start: Int, end: Int): HttpResponse<ByteArray> =
        client.send(HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(30))
            .header("Range", "bytes=$start-$end").GET().build(), HttpResponse.BodyHandlers.ofByteArray())
}
