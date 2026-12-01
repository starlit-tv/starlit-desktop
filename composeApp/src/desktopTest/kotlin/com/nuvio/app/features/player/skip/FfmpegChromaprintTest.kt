package com.nuvio.app.features.player.skip

import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue

class FfmpegChromaprintTest {
    @Test
    fun decodesLittleEndianPointsAndRejectsMalformedOutput() {
        assertContentEquals(
            intArrayOf(0x04030201, -1),
            FfmpegChromaprint.decode(byteArrayOf(1, 2, 3, 4, -1, -1, -1, -1)),
        )
        assertNull(FfmpegChromaprint.decode(byteArrayOf(1, 2, 3)))
        assertNull(FfmpegChromaprint.decode(ByteArray((ChromaprintMatcher.MAX_POINTS + 1) * 4)))
    }

    // Opt-in smoke test: exercises a real Chromaprint-enabled FFmpeg, not a mock.
    @Test
    fun matchesSyntheticAudioThroughFfmpeg() = runBlocking {
        assumeTrue(System.getenv("STARLIT_TEST_FFMPEG") == "1")
        val packagedResources = System.getenv("STARLIT_TEST_FFMPEG_PACKAGE_DIR")
        val ffmpeg = assertNotNull(
            if (packagedResources == null) FfmpegChromaprint.installed()
            else FingerprintRuntimeResolver.resolve(packagedResources, "", windows = true, architecture = "amd64"),
        )
        val directory = Files.createTempDirectory("starlit-fingerprint").toFile()
        val left = File(directory, "first.wav")
        val right = File(directory, "second.wav")
        val durationFixture = File(directory, "duration.wav")
        try {
            val theme = audio(3, 340)
            writeWav(left, audio(1, 80) + theme + audio(4, 120))
            writeWav(right, audio(2, 140) + theme + audio(5, 120))
            writeWav(durationFixture, ShortArray(601 * SAMPLE_RATE))
            val duration = assertNotNull(ffmpeg.duration(durationFixture))
            assertTrue(abs(duration - 601.0) < 0.1)
            val first = assertNotNull(ffmpeg.fingerprint(left, 0.0, 100))
            val second = assertNotNull(ffmpeg.fingerprint(right, 0.0, 100))
            val data = right.readBytes()
            val rangeSource = object : FingerprintRangeSource {
                override val size = data.size.toLong()
                override val identity = "synthetic-audio"
                override val permitsAutomatic = false
                override fun availableEnd(start: Long, end: Long) = end
                override fun copy(start: Long, end: Long, output: OutputStream) =
                    output.write(data, start.toInt(), (end - start + 1).toInt())
                override fun close() = Unit
            }
            FingerprintRangeRelay(rangeSource).use { relay ->
                val streamed = assertNotNull(ffmpeg.fingerprint(relay, 0.0, 100, 0))
                assertContentEquals(second, streamed)
            }
            val matched = assertNotNull(ChromaprintMatcher.match(first, second, 120.0))
            assertTrue(abs(matched.start - 80 * ChromaprintMatcher.POINT_SECONDS) < 4.0, matched.toString())
            assertTrue(abs(matched.end - 420 * ChromaprintMatcher.POINT_SECONDS) < 4.0, matched.toString())
        } finally {
            left.delete()
            right.delete()
            durationFixture.delete()
            directory.delete()
        }
    }

    private fun audio(seed: Int, hops: Int): ShortArray {
        val rng = Random(seed)
        val tones = List((hops + 3) / 4) {
            DoubleArray(4) { 130.0 * Math.pow(2.0, rng.nextInt(0, 42) / 12.0) }
        }
        return ShortArray(hops * 1365) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            val chord = tones[i / (4 * 1365)]
            val signal = chord.sumOf { sin(2 * PI * t * it) + 0.3 * sin(4 * PI * t * it) }
            (signal * 4200).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun writeWav(file: File, samples: ShortArray) {
        val dataSize = samples.size * 2
        val bytes = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVEfmt ".toByteArray())
        bytes.putInt(16).putShort(1.toShort()).putShort(1.toShort())
        bytes.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2.toShort()).putShort(16.toShort())
        bytes.put("data".toByteArray()).putInt(dataSize)
        samples.forEach { bytes.putShort(it) }
        file.writeBytes(bytes.array())
    }

    private companion object {
        const val SAMPLE_RATE = 11025
    }
}
