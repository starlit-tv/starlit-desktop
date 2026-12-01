package com.nuvio.app.features.player.skip

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Local files only; never opens stream URLs, playlists, or provider credentials. */
internal class FfmpegChromaprint(private val executable: File) {
    suspend fun duration(file: File): Double? = withContext(Dispatchers.IO) {
        val probe = File(executable.parentFile, if (executable.name.endsWith(".exe", true)) "ffprobe.exe" else "ffprobe")
        if (!probe.isFile || !probe.canExecute()) return@withContext null
        val arguments = listOf(
            probe.absolutePath, "-v", "error", "-protocol_whitelist", "file,pipe",
            "-format_whitelist", FORMATS, "-show_entries", "format=duration",
            "-of", "default=noprint_wrappers=1:nokey=1", file.absolutePath,
        )
        try {
            capture(arguments, 256)?.decodeToString()?.trim()?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 600.0 }
        } catch (_: java.io.IOException) {
            null
        }
    }

    suspend fun fingerprint(file: File, start: Double, seconds: Int): IntArray? = withContext(Dispatchers.IO) {
        if (!start.isFinite() || start < 0 || seconds !in 1..OPENING_SECONDS) return@withContext null
        val arguments = mutableListOf(
            executable.absolutePath, "-hide_banner", "-loglevel", "error", "-nostdin",
            "-protocol_whitelist", "file,pipe", "-format_whitelist", FORMATS,
            "-threads", "1", "-filter_threads", "1",
        )
        if (start > 0) arguments += listOf("-ss", start.toString())
        arguments += listOf(
            "-i", file.absolutePath, "-t", "$seconds", "-map", "0:a:0",
            "-vn", "-sn", "-dn", "-ac", "2", "-threads", "1",
            "-f", "chromaprint", "-algorithm", "1", "-fp_format", "raw", "pipe:1",
        )
        val bytes = try {
            capture(arguments, ChromaprintMatcher.MAX_POINTS * Int.SIZE_BYTES)
        } catch (_: java.io.IOException) {
            null
        }
        bytes?.let(::decode)
    }

    private suspend fun capture(arguments: List<String>, limit: Int): ByteArray? = coroutineScope {
        val process = ProcessBuilder(arguments).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val reader = async(Dispatchers.IO) {
            try {
                process.inputStream.readNBytes(limit + 1)
            } catch (_: java.io.IOException) {
                null
            }
        }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                currentCoroutineContext().ensureActive()
                if (System.nanoTime() >= deadline) {
                    process.destroyForcibly()
                    return@coroutineScope null
                }
            }
            if (process.exitValue() != 0) return@coroutineScope null
            reader.await()?.takeIf { it.size <= limit }
        } finally {
            // The process is not owned by the player. Cancel it on source change,
            // profile change, timeout or screen exit; never seek the active player.
            if (process.isAlive) process.destroyForcibly()
            process.inputStream.close()
            process.outputStream.close()
            process.errorStream.close()
        }
    }

    companion object {
        const val OPENING_SECONDS = 360
        const val ENDING_SECONDS = 180
        private const val FORMATS = "matroska,webm,mov,mp4,m4a,3gp,3g2,mj2,avi,mpegts,mpeg,flv,ogg,wav"

        fun installed(): FfmpegChromaprint? {
            val name = if (System.getProperty("os.name").startsWith("Windows", true)) "ffmpeg.exe" else "ffmpeg"
            val executable = System.getenv("PATH").orEmpty().split(File.pathSeparator)
                .asSequence().filter { it.isNotBlank() }
                .map { File(it.trim('"')) }
                .filter { it.isAbsolute }
                .map { File(it, name) }
                .firstOrNull { it.isFile && it.canExecute() } ?: return null
            return FfmpegChromaprint(executable)
        }

        internal fun decode(bytes: ByteArray): IntArray? {
            if (bytes.isEmpty() || bytes.size % Int.SIZE_BYTES != 0 ||
                bytes.size / Int.SIZE_BYTES > ChromaprintMatcher.MAX_POINTS) return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            return IntArray(buffer.remaining()).also { buffer.get(it) }
        }
    }
}
