package com.nuvio.app.features.p2p

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.downloads.DownloadTorrentCacheOwnership
import com.nuvio.engine.NuvioEngineRuntime
import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale

internal object DesktopStarlitEngine {
    private val runtimeDelegate = lazy { load() }
    fun runtime(): NuvioEngineRuntime = runtimeDelegate.value

    /** Shared by playback and downloads, whose own session directories are deleted after use. */
    val swarmCache by lazy { TorrentSwarmCache(DesktopStorage.cacheDir.resolve("starlit-swarm")) }

    private fun load(): NuvioEngineRuntime {
        val os = System.getProperty("os.name").lowercase(Locale.ROOT)
        val arch = when (System.getProperty("os.arch").lowercase(Locale.ROOT)) {
            "amd64", "x86_64" -> "x64"
            "arm64", "aarch64" -> "arm64"
            else -> error("Unsupported torrent engine architecture")
        }
        val (platform, filename) = when {
            os.startsWith("windows") && arch == "x64" -> "windows-x64" to "nuvio_engine.dll"
            os.startsWith("linux") && arch == "x64" -> "linux-x64" to "libnuvio_engine.so"
            os.startsWith("mac") -> "macos-$arch" to "libnuvio_engine.dylib"
            else -> error("Unsupported torrent engine platform")
        }
        val base = "/starlit-engine/$platform/"
        val resourceFilename = if (platform.startsWith("macos-")) "$filename.payload" else filename
        fun resource(name: String) = checkNotNull(javaClass.getResourceAsStream(base + name)) {
            "Bundled torrent engine is missing"
        }
        val expected = resource("SHA256").bufferedReader().use { it.readText().trim() }
        require(expected.matches(Regex("[0-9a-f]{64}")))
        val pinned = checkNotNull(javaClass.getResourceAsStream("/starlit-engine/PINNED_REVISION"))
            .bufferedReader().use { it.readText().trim() }
        check(resource("REVISION").bufferedReader().use { it.readText().trim() } == pinned)
        val root = DesktopStorage.cacheDir.resolve("starlit-native")
        Files.createDirectories(root)
        val directory = root.resolve(expected)
        Files.createDirectories(directory)
        check(Files.isDirectory(directory, NOFOLLOW_LINKS) && directory.toRealPath().startsWith(root.toRealPath()))
        val library = directory.resolve(filename)
        if (!Files.exists(library, NOFOLLOW_LINKS)) {
            val temporary = Files.createTempFile(directory, "engine-", ".tmp")
            try {
                resource(resourceFilename).use { Files.copy(it, temporary, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
                check(sha256(temporary) == expected) { "Bundled torrent engine checksum mismatch" }
                // A concurrent app instance may already have published the same immutable bytes.
                try { Files.move(temporary, library) } catch (_: FileAlreadyExistsException) { }
            } finally { Files.deleteIfExists(temporary) }
        }
        check(Files.isRegularFile(library, NOFOLLOW_LINKS) && sha256(library) == expected) {
            "Bundled torrent engine checksum mismatch"
        }
        return NuvioEngineRuntime.load(library.toFile())
    }

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

}

/** Dedicated playback lease, separate from downloads and other app processes. */
internal class StarlitPlaybackCache {
    private val key = "0".repeat(40)
    private val ownership = DownloadTorrentCacheOwnership(DesktopStorage.cacheDir.resolve("starlit-playback"))
        .also { it.scavenge() }
    private val pieces = ownership.claim(key).also { ownership.recordProcessId(key, ProcessHandle.current().pid()) }
    val backend = StarlitEngineBackend(pieces.parentFile.resolve("config"), pieces, DesktopStarlitEngine::runtime,
        swarmCache = DesktopStarlitEngine.swarmCache)
    fun clear(): Long = ownership.clearOwnedContents(key) + DesktopStarlitEngine.swarmCache.clear()
}
