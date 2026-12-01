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

/** Local files or an isolated, bounded loopback relay; never passes provider URLs or headers to FFmpeg. */
internal class FfmpegChromaprint(private val executable: File, private val probe: File) {
    internal fun available(): Boolean =
        executable.isFile && executable.canExecute() && probe.isFile && probe.canExecute()

    suspend fun duration(file: File): Double? = durationInput(file.absolutePath, false)

    suspend fun duration(relay: FingerprintRangeRelay): Double? = durationInput(relay.url, true)

    private suspend fun durationInput(input: String, relay: Boolean): Double? = withContext(Dispatchers.IO) {
        if (!probe.isFile || !probe.canExecute()) return@withContext null
        val arguments = mutableListOf(
            probe.absolutePath, "-v", "error", "-protocol_whitelist", protocols(relay),
            "-format_whitelist", FORMATS, "-show_entries", "format=duration",
            "-of", "default=noprint_wrappers=1:nokey=1",
        )
        if (relay) arguments += RELAY_OPTIONS
        arguments += input
        try {
            capture(arguments, 256)?.decodeToString()?.trim()?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 600.0 }
        } catch (_: java.io.IOException) {
            null
        }
    }

    suspend fun fingerprint(file: File, start: Double, seconds: Int, audioOrdinal: Int = 0): IntArray? =
        fingerprintInput(file.absolutePath, false, start, seconds, audioOrdinal)

    suspend fun fingerprint(relay: FingerprintRangeRelay, start: Double, seconds: Int, audioOrdinal: Int): IntArray? =
        fingerprintInput(relay.url, true, start, seconds, audioOrdinal)

    private suspend fun fingerprintInput(input: String, relay: Boolean, start: Double, seconds: Int, audioOrdinal: Int): IntArray? = withContext(Dispatchers.IO) {
        if (!start.isFinite() || start < 0 || seconds !in 1..OPENING_SECONDS || audioOrdinal !in 0..31) return@withContext null
        val arguments = mutableListOf(
            executable.absolutePath, "-hide_banner", "-loglevel", "error", "-nostdin", "-xerror",
            "-protocol_whitelist", protocols(relay), "-format_whitelist", FORMATS,
            "-threads", "1", "-filter_threads", "1",
        )
        if (relay) arguments += RELAY_OPTIONS
        if (start > 0) arguments += listOf("-ss", start.toString())
        arguments += listOf(
            "-i", input, "-t", "$seconds", "-map", "0:a:$audioOrdinal",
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

    internal suspend fun supportsChromaprint(): Boolean = try {
        val muxers = capture(listOf(executable.absolutePath, "-hide_banner", "-muxers"), 64 * 1024, 3)
            ?.decodeToString().orEmpty()
        val hasMuxer = Regex("(?m)^\\s*E\\s+chromaprint\\s+.*$").containsMatchIn(muxers)
        hasMuxer && capture(listOf(probe.absolutePath, "-version"), 64 * 1024, 3)
            ?.decodeToString()?.startsWith("ffprobe version") == true
    } catch (_: java.io.IOException) {
        false
    }

    private suspend fun capture(arguments: List<String>, limit: Int, timeoutSeconds: Long = 20): ByteArray? = coroutineScope {
        val process = ProcessBuilder(arguments).directory(executable.parentFile)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val reader = async(Dispatchers.IO) {
            try {
                process.inputStream.readNBytes(limit + 1)
            } catch (_: java.io.IOException) {
                null
            }
        }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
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
        // Persistent loopback connections avoid Windows HTTP soft-seek truncation.
        private val RELAY_OPTIONS = listOf(
            "-rw_timeout", "2500000", "-seekable", "1", "-icy", "0", "-multiple_requests", "1",
        )
        private fun protocols(relay: Boolean) = if (relay) "http,tcp,pipe" else "file,pipe"
        const val OPENING_SECONDS = 360
        const val ENDING_SECONDS = 180
        private const val FORMATS = "matroska,webm,mov,mp4,m4a,3gp,3g2,mj2,avi,mpegts,mpeg,flv,ogg,wav"

        suspend fun installed(): FfmpegChromaprint? = FingerprintRuntimeResolver.installed()

        internal fun decode(bytes: ByteArray): IntArray? {
            if (bytes.isEmpty() || bytes.size % Int.SIZE_BYTES != 0 ||
                bytes.size / Int.SIZE_BYTES > ChromaprintMatcher.MAX_POINTS) return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            return IntArray(buffer.remaining()).also { buffer.get(it) }
        }
    }
}
