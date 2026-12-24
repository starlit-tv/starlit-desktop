package com.nuvio.app.features.p2p

import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.DesktopStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.net.URI
import java.net.InetAddress
import java.net.ServerSocket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import kotlin.random.Random

internal interface DesktopTorrentBackend {
    suspend fun prepare(settings: P2pSettingsUiState)
    suspend fun restart(settings: P2pSettingsUiState)
    suspend fun dropTorrent(hash: String)
    suspend fun stop()
    suspend fun addTorrent(magnetLink: String): String
    /** Private playback passes [remember] = false: nothing about the torrent may be kept for later sessions. */
    suspend fun addTorrent(magnetLink: String, remember: Boolean): String = addTorrent(magnetLink)
    suspend fun getTorrentStats(hash: String): TorrServerStats
    suspend fun getTorrentFiles(hash: String): List<TorrServerFile> = getTorrentStats(hash).files
    suspend fun tryGetTorrentStats(hash: String): TorrServerStats? = getTorrentStats(hash)
    suspend fun isHealthy(): Boolean
    suspend fun getStreamUrl(magnetLink: String, fileIdx: Int): String
    suspend fun closeStream(url: String) {}
}

internal class DesktopTorrentEngineUnavailable(
    message: String,
    cause: Throwable? = null,
    val httpStatusCode: Int? = null,
) : Exception(message, cause)

/** The torrent library binds TCP and UDP to the same port; TCP autoselection alone can collide on Windows. */
internal fun availableTorrentPeerPort(candidate: () -> Int = { Random.nextInt(20_000, 49_152) }): Int {
    var lastFailure: SocketException? = null
    repeat(128) {
        try {
            // Server ports below the default Windows ephemeral range avoid most VPN/Hyper-V exclusions.
            val port = candidate()
            ServerSocket().use { tcp ->
                tcp.reuseAddress = false
                tcp.bind(InetSocketAddress(port))
                DatagramSocket(null).use { udp ->
                    udp.reuseAddress = false
                    udp.bind(InetSocketAddress(tcp.localPort))
                    return tcp.localPort
                }
            }
        } catch (e: SocketException) {
            lastFailure = e
            // Choose another port if UDP is occupied or excluded by Windows.
        }
    }
    throw DesktopTorrentEngineUnavailable("Cannot find an available TCP/UDP torrent port. Check your VPN or firewall and retry.", lastFailure)
}

internal suspend fun sendTorrServerRequest(client: HttpClient, request: HttpRequest): HttpResponse<String> =
    try {
        runInterruptible(Dispatchers.IO) { client.send(request, HttpResponse.BodyHandlers.ofString()) }
    } catch (e: IOException) {
        throw DesktopTorrentEngineUnavailable("Torrent engine is not responding", e)
    }

/** TorrServer also stores an open SQLite database at --path. A child left running after a
 * crashed app can prevent the next launch from starting if both share that directory.
 * Keep process state in a unique local-cache directory; playback preferences are supplied
 * by P2pSettingsRepository on every start and the torrent piece cache stays separate.
 */
internal fun desktopTorrServerSessionDirectory(
    cacheDirectory: File = DesktopStorage.cacheDir.toFile(),
): File = File(
    cacheDirectory,
    "torrserver-runtime/${ProcessHandle.current().pid()}-${UUID.randomUUID()}",
)

internal class TorrServerBackend(
    private val configurationDirectory: File = desktopTorrServerSessionDirectory(),
    private val cacheDirectory: File = DesktopStorage.cacheDir.resolve("torrents").toFile(),
    binaryFile: File? = null,
) : DesktopTorrentBackend {
    private val binary = TorrServerBinary(configurationDirectory, binaryFile)
    private val api = TorrServerApi(binary, cacheDirectory)
    val processId: Long? get() = binary.processId
    private var preparedSettings: P2pSettingsUiState? = null

    override suspend fun prepare(settings: P2pSettingsUiState) {
        if (preparedSettings == settings.copy(p2pEnabled = false, hideTorrentStats = false) && binary.isRunning()) return
        restart(settings)
    }

    override suspend fun restart(settings: P2pSettingsUiState) {
        stop()
        prepareTorrServerSettingsFile(configurationDirectory, cacheDirectory, settings)
        repeat(3) { attempt ->
            try {
                binary.start()
                api.configure(settings)
                preparedSettings = settings.copy(p2pEnabled = false, hideTorrentStats = false)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: DesktopTorrentEngineUnavailable) {
                stop()
                if (attempt == 2) throw e
                delay(250L * (attempt + 1))
            }
        }
    }
    override suspend fun stop() = withContext(Dispatchers.IO) { preparedSettings = null; binary.stop() }
    override suspend fun dropTorrent(hash: String) = api.dropTorrent(hash)
    override suspend fun addTorrent(magnetLink: String): String = api.addTorrent(magnetLink)
    override suspend fun getTorrentStats(hash: String): TorrServerStats = api.getTorrentStats(hash)
    override suspend fun isHealthy(): Boolean = binary.processId != null && binary.isRunning()
    override suspend fun getStreamUrl(magnetLink: String, fileIdx: Int): String = api.getStreamUrl(magnetLink, fileIdx)
}

private class TorrServerBinary(
    private val configurationDirectory: File,
    private val suppliedBinary: File?,
) {
    private val log = Logger.withTag("TorrServerBinary")
    private val healthClient by lazy {
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2))
            .build()
    }
    @Volatile private var process: Process? = null
    val processId: Long? get() = process?.takeIf { it.isAlive }?.pid()
    private var port = 0
    private var resolvedBinary: File? = null

    val baseUrl: String get() = "http://127.0.0.1:$port"

    suspend fun start() = withContext(Dispatchers.IO) {
        port = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1")).use { it.localPort }

        val binaryFile = resolveBinaryFile()
        if (!binaryFile.canExecute()) {
            binaryFile.setExecutable(true)
        }

        val configDir = configurationDirectory.also { it.mkdirs() }
        val processBuilder = ProcessBuilder(
            binaryFile.absolutePath,
            "--port",
            port.toString(),
            "--ip",
            "127.0.0.1",
            "--torrentaddr",
            ":${availableTorrentPeerPort()}",
            "--path",
            configDir.absolutePath,
        )
        processBuilder.directory(configDir)
        processBuilder.redirectErrorStream(true)

        log.d { "Starting TorrServer on port $port from ${binaryFile.absolutePath}" }
        process = processBuilder.start()

        val proc = process!!
        Thread {
            try {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    log.d { "[server] $line" }
                }
            } catch (_: Exception) {
            }
        }.apply {
            name = "nuvio-torrserver-output"
            isDaemon = true
            start()
        }

        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STARTUP_TIMEOUT_MS)
        while (System.nanoTime() < deadline) {
            if (isRunning()) {
                log.d { "TorrServer started successfully" }
                return@withContext
            }
            if (!isProcessAlive(process)) {
                val exitCode = process?.exitValue() ?: -1
                process = null
                throw DesktopTorrentEngineUnavailable("TorrServer process died on startup (exit code $exitCode)")
            }
            delay(HEALTH_CHECK_INTERVAL_MS)
        }

        stop()
        throw DesktopTorrentEngineUnavailable("TorrServer failed to start within ${STARTUP_TIMEOUT_MS / 1000}s")
    }

    suspend fun isRunning(): Boolean =
        try {
            // A healthy /echo alone could belong to an unrelated loopback process.
            if (!isProcessAlive(process)) false else {
                val request = HttpRequest.newBuilder(URI.create("$baseUrl/echo"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build()
                val response = runInterruptible(Dispatchers.IO) { healthClient.send(request, HttpResponse.BodyHandlers.discarding()) }
                response.statusCode() in 200..299
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }

    fun stop() {
        val proc = process ?: return
        try {
            proc.destroy()
            if (!proc.waitFor(3_000L, TimeUnit.MILLISECONDS) && isProcessAlive(proc)) {
                proc.destroyForcibly()
                if (!proc.waitFor(3_000L, TimeUnit.MILLISECONDS)) {
                    throw DesktopTorrentEngineUnavailable("TorrServer child did not exit after forced termination")
                }
            }
        } catch (e: DesktopTorrentEngineUnavailable) {
            throw e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { proc.destroyForcibly() }
            throw DesktopTorrentEngineUnavailable("Interrupted while stopping TorrServer child", e)
        } catch (e: Exception) {
            runCatching { proc.destroyForcibly() }
            throw DesktopTorrentEngineUnavailable("Could not stop TorrServer child", e)
        } finally {
            // Download cache retirement must never run while the child still owns its files.
            if (!isProcessAlive(proc)) process = null
        }
        if (isProcessAlive(proc)) throw DesktopTorrentEngineUnavailable("TorrServer child is still running")
        log.d { "TorrServer stopped" }
    }

    private fun isProcessAlive(proc: Process?): Boolean =
        proc?.isAlive == true

    private fun resolveBinaryFile(): File {
        resolvedBinary?.takeIf(File::isFile)?.let { return it }
        return findBinaryFile().also { resolvedBinary = it }
    }

    private fun findBinaryFile(): File {
        suppliedBinary?.let { return it }
        configuredBinaryPath()?.let { configured ->
            val file = File(configured)
            if (file.exists()) return file
            throw P2pStreamingException("Configured TorrServer binary was not found at ${file.absolutePath}")
        }

        val platform = DesktopTorrServerPlatform.current()
        localBinaryCandidates(platform)
            .firstOrNull(File::exists)
            ?.let { return it }

        extractBundledBinary(platform)?.let { return it }

        throw P2pStreamingException(
            "TorrServer desktop binary not found for ${platform.resourceDir}. " +
                "Set -Dnuvio.torrserver.binary=/absolute/path/to/TorrServer or " +
                "NUVIO_TORRSERVER_BINARY, or bundle /torrserver/${platform.resourceDir}/${platform.binaryName}.",
        )
    }

    private fun configuredBinaryPath(): String? =
        System.getProperty("nuvio.torrserver.binary")
            ?.takeIf { it.isNotBlank() }
            ?: System.getenv("NUVIO_TORRSERVER_BINARY")?.takeIf { it.isNotBlank() }

    private fun localBinaryCandidates(platform: DesktopTorrServerPlatform): List<File> =
        listOf(
            File("composeApp/build/native/torrserver/${platform.resourceDir}/${platform.binaryName}"),
            File("build/native/torrserver/${platform.resourceDir}/${platform.binaryName}"),
            File("composeApp/src/desktopMain/native/torrserver/${platform.resourceDir}/${platform.binaryName}"),
            File("composeApp/src/desktopMain/torrserver/${platform.resourceDir}/${platform.binaryName}"),
            File("composeApp/src/desktopMain/resources/torrserver/${platform.resourceDir}/${platform.binaryName}"),
            File("vendor/TorrServer/dist/${platform.distFileName}"),
            File("vendor/TorrServer/dist/${platform.binaryName}"),
        )

    private fun extractBundledBinary(platform: DesktopTorrServerPlatform): File? = synchronized(extractionLock) {
        val resource = "/torrserver/${platform.resourceDir}/${platform.binaryName}"
        val input = P2pStreamingEngine::class.java.getResourceAsStream(resource) ?: return@synchronized null
        val dir = DesktopStorage.rootDir.resolve("torrserver/bin/${platform.resourceDir}").toFile().apply { mkdirs() }
        val bundled = input.use { it.readBytes() }
        // Versioned binary names keep a running previous app release from having
        // its executable overwritten by another app instance installing an update.
        val digest = MessageDigest.getInstance("SHA-256").digest(bundled)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        val suffix = if (platform.binaryName.endsWith(".exe")) ".exe" else ""
        val file = File(dir, "TorrServer-$digest$suffix")
        if (file.isFile && file.length() == bundled.size.toLong() && file.inputStream().use { it.readBytes() }.contentEquals(bundled)) return@synchronized file
        val tempFile = Files.createTempFile(dir.toPath(), "torrserver-", ".tmp").toFile()
        try {
            bundled.inputStream().use { source ->
                tempFile.outputStream().use { target -> source.copyTo(target) }
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                try {
                    Files.move(tempFile.toPath(), file.toPath())
                } catch (_: FileAlreadyExistsException) {
                    // Concurrent launches may publish the same immutable binary.
                }
            } catch (_: FileAlreadyExistsException) {
                // Another launch published the exact same bundle first.
            } catch (error: IOException) {
                // Windows may refuse to rename over an executable another Nuvio
                // instance is already running. Reuse it only if bytes agree.
                if (!file.isFile || file.length() != bundled.size.toLong() ||
                    !file.inputStream().use { it.readBytes() }.contentEquals(bundled)
                ) throw error
            }
        } finally {
            Files.deleteIfExists(tempFile.toPath())
        }
        check(file.isFile && file.length() == bundled.size.toLong() &&
            file.inputStream().use { it.readBytes() }.contentEquals(bundled)) {
            "Bundled TorrServer executable was replaced during extraction"
        }
        file.setExecutable(true)
        file
    }

    companion object {
        private const val STARTUP_TIMEOUT_MS = 30_000L
        private const val HEALTH_CHECK_INTERVAL_MS = 200L
        private val extractionLock = Any()
    }
}

private data class DesktopTorrServerPlatform(
    val resourceDir: String,
    val distFileName: String,
    val binaryName: String,
) {
    companion object {
        fun current(): DesktopTorrServerPlatform {
            val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
            val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
            val os = when {
                osName.contains("mac") -> DesktopTorrServerOs(resourceName = "macos", distName = "darwin")
                osName.contains("win") -> DesktopTorrServerOs(resourceName = "windows", distName = "windows")
                osName.contains("linux") -> DesktopTorrServerOs(resourceName = "linux", distName = "linux")
                else -> throw P2pStreamingException("Unsupported desktop OS for TorrServer: $osName")
            }
            val archName = when (arch) {
                "aarch64", "arm64" -> "arm64"
                "amd64", "x86_64", "x64" -> "amd64"
                "x86", "i386", "i686" -> "386"
                else -> throw P2pStreamingException("Unsupported desktop architecture for TorrServer: $arch")
            }
            val extension = if (os.distName == "windows") ".exe" else ""
            return DesktopTorrServerPlatform(
                resourceDir = "${os.resourceName}-$archName",
                distFileName = "TorrServer-${os.distName}-$archName$extension",
                binaryName = "TorrServer$extension",
            )
        }
    }
}

private data class DesktopTorrServerOs(
    val resourceName: String,
    val distName: String,
)

internal data class TorrServerFile(
    val id: Int,
    val path: String,
    val length: Long,
)

internal data class TorrServerStats(
    val downloadSpeed: Long,
    val uploadSpeed: Long,
    val peers: Int,
    val seeds: Int,
    val preloadedBytes: Long,
    val loadedSize: Long,
    val torrentSize: Long,
    val files: List<TorrServerFile>,
    val verifiedBytes: Long = 0,
    val deliveredBytes: Long = 0,
    val protectedBytes: Long = 0,
    /** Peers the swarm has told us about, connected or not. */
    val knownPeers: Int = 0,
    /** Connected peers that are currently sending us data. */
    val downloadingPeers: Int = 0,
    /** Payload uploaded to other peers since the engine started. */
    val uploadedBytes: Long = 0,
)

private class TorrServerApi(
    private val binary: TorrServerBinary,
    private val cacheDirectory: File,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val client by lazy {
        // TorrServer serves cleartext HTTP/1.1; avoid an h2c upgrade on the first POST.
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2))
            .build()
    }

    private val baseUrl: String get() = binary.baseUrl

    suspend fun configure(settings: P2pSettingsUiState) = withContext(Dispatchers.IO) {
        val current = readSettingsWhenReady()
        val cacheDir = cacheDirectory.also { it.mkdirs() }
        val configured = desktopTorrentSettings(current, settings, cacheDir.absolutePath)
        if (configured == current) return@withContext
        postJson("/settings", buildJsonObject {
            put("action", "set")
            put("sets", configured)
        })
    }

    private suspend fun readSettingsWhenReady(): JsonObject {
        repeat(3) { attempt ->
            try {
                return postJson("/settings", buildJsonObject { put("action", "get") })
                    ?: throw DesktopTorrentEngineUnavailable("Cannot read torrent engine settings")
            } catch (e: DesktopTorrentEngineUnavailable) {
                if (attempt == 2) throw e
                delay(500L)
            }
        }
        error("Unreachable")
    }

    suspend fun addTorrent(magnetLink: String): String {
        val response = postJson("/torrents", buildJsonObject {
            put("action", "add")
            put("link", magnetLink)
            put("save_to_db", false)
        })
        return response?.stringOrNull("hash")?.takeIf { it.isNotBlank() }
            ?: throw DesktopTorrentEngineUnavailable("Torrent engine did not add the torrent")
    }

    suspend fun getTorrentStats(hash: String): TorrServerStats {
        val stats = postJson("/torrents", buildJsonObject {
            put("action", "get")
            put("hash", hash)
        }) ?: throw DesktopTorrentEngineUnavailable("Torrent engine returned no status")
        return parseTorrServerStats(stats)
    }

    suspend fun dropTorrent(hash: String) {
        postJson("/torrents", buildJsonObject { put("action", "drop"); put("hash", hash) })
    }

    fun getStreamUrl(magnetLink: String, fileIdx: Int): String {
        val encodedLink = URLEncoder.encode(magnetLink, Charsets.UTF_8.name())
        return "$baseUrl/stream?link=$encodedLink&index=$fileIdx&play"
    }

    private suspend fun postJson(path: String, body: JsonObject): JsonObject? {
        val request = HttpRequest.newBuilder(URI.create("$baseUrl$path"))
            // Applying settings rebuilds the torrent client and can wait for old uTP sockets to close.
            .timeout(Duration.ofSeconds(if (path == "/settings" && body.stringOrNull("action") == "set") 45 else 8))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()
        val response = sendTorrServerRequest(client, request)
        if (response.statusCode() !in 200..299) {
            throw DesktopTorrentEngineUnavailable(
                "Torrent engine request failed (HTTP ${response.statusCode()})",
                httpStatusCode = response.statusCode(),
            )
        }
        // Settings writes return a successful empty body, not a JSON object.
        val raw = response.body().orEmpty()
        if (raw.isBlank()) return null
        return try {
            json.parseToJsonElement(raw).jsonObject
        } catch (e: Exception) {
            throw DesktopTorrentEngineUnavailable("Torrent engine returned invalid status", e)
        }
    }
}

internal fun parseTorrServerStats(stats: JsonObject): TorrServerStats {
    val files = stats.arrayOrEmpty("file_stats").mapIndexed { index, file ->
        val obj = file.jsonObject
        TorrServerFile(
            id = obj.intOrDefault("id", index + 1),
            path = obj.stringOrNull("path").orEmpty(),
            length = obj.longOrDefault("length", 0L),
        )
    }
    return TorrServerStats(
        downloadSpeed = stats.longOrDefault("download_speed", 0L),
        uploadSpeed = stats.longOrDefault("upload_speed", 0L),
        peers = stats.intOrDefault("active_peers", 0),
        seeds = stats.intOrDefault("connected_seeders", 0),
        preloadedBytes = stats.longOrDefault("preloaded_bytes", 0L),
        loadedSize = stats.longOrDefault("loaded_size", 0L),
        torrentSize = stats.longOrDefault("torrent_size", 0L),
        files = files,
    )
}

private fun JsonObject.stringOrNull(key: String): String? =
    this[key]?.jsonPrimitive?.contentOrNull

private fun JsonObject.intOrDefault(key: String, default: Int): Int =
    this[key]?.jsonPrimitive?.intOrNull ?: default

private fun JsonObject.longOrDefault(key: String, default: Long): Long =
    // TorrServer reports rate fields (download_speed/upload_speed) as floats, so
    // longOrNull returns null for them; fall back to the double value truncated.
    this[key]?.jsonPrimitive?.let { it.longOrNull ?: it.doubleOrNull?.toLong() } ?: default

private fun JsonObject.arrayOrEmpty(key: String): JsonArray =
    (this[key] as? JsonArray) ?: JsonArray(emptyList())
