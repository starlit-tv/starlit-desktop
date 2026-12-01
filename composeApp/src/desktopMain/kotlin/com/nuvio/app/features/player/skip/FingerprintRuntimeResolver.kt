package com.nuvio.app.features.player.skip

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object FingerprintRuntimeResolver {
    private val lock = Mutex()
    private var selected: FfmpegChromaprint? = null

    suspend fun installed(): FfmpegChromaprint? = withContext(Dispatchers.IO) {
        lock.withLock {
            selected?.takeIf(FfmpegChromaprint::available) ?: resolve(
                System.getProperty("compose.application.resources.dir"),
                System.getenv("PATH"),
                System.getProperty("os.name").startsWith("Windows", true),
                System.getProperty("os.arch"),
            ).also { selected = it }
        }
    }

    internal suspend fun resolve(
        resourcesDir: String?,
        path: String?,
        windows: Boolean,
        architecture: String,
    ): FfmpegChromaprint? {
        val bundled = resourcesDir?.let(::File)?.takeIf(File::isAbsolute)?.resolve("fingerprint-runtime")
        if (windows && architecture.lowercase() in setOf("amd64", "x86_64") && bundled != null) {
            val hashes = bundledHashes()
            if (verifyFiles(bundled, hashes)) {
                pair(bundled, windows)?.takeIf { it.supportsChromaprint() }?.let { return it }
            }
        }
        for (candidate in pathDirectories(path, bundled)) {
            pair(candidate, windows)?.takeIf { it.supportsChromaprint() }?.let { return it }
        }
        return null
    }

    internal fun pathDirectories(path: String?, bundled: File?): Sequence<File> {
        val excluded = bundled?.let { runCatching { it.canonicalFile }.getOrNull() }
        return path.orEmpty().split(File.pathSeparator).asSequence()
            .filter { it.isNotBlank() }
            .map { File(it.trim('"')) }
            .filter(File::isAbsolute)
            .mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
            .filter { it != excluded }
            .distinct()
    }

    internal fun pair(directory: File, windows: Boolean): FfmpegChromaprint? {
        val suffix = if (windows) ".exe" else ""
        val executable = directory.resolve("ffmpeg$suffix")
        val probe = directory.resolve("ffprobe$suffix")
        if (!executable.isFile || !executable.canExecute() || !probe.isFile || !probe.canExecute()) return null
        return FfmpegChromaprint(executable, probe)
    }

    private fun bundledHashes(): Map<String, String> {
        val properties = Properties()
        val stream = FingerprintRuntimeResolver::class.java.getResourceAsStream(
            "/fingerprint-runtime/windows-x64.properties",
        ) ?: return emptyMap()
        stream.use(properties::load)
        return properties.stringPropertyNames().filter { it.startsWith("file.") }
            .associate { it.removePrefix("file.") to properties.getProperty(it) }
    }

    internal fun verifyFiles(directory: File, hashes: Map<String, String>): Boolean {
        if (hashes.isEmpty() || !directory.isDirectory || Files.isSymbolicLink(directory.toPath())) return false
        // Unexpected DLLs must not be loaded from a partially replaced bundle.
        val entries = directory.listFiles() ?: return false
        if (entries.map(File::getName).toSet() != hashes.keys + "PROVENANCE.txt") return false
        if (entries.any { !it.isFile || Files.isSymbolicLink(it.toPath()) }) return false
        return hashes.all { (name, expected) ->
            val file = directory.resolve(name)
            hash(file) == expected
        }
    }

    private fun hash(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        HexFormat.of().formatHex(digest.digest())
    } catch (_: IOException) {
        null
    }
}
