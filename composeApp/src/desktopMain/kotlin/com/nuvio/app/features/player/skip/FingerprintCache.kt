package com.nuvio.app.features.player.skip

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import kotlin.math.abs

/** Opaque source and account keys only; no URLs, file paths, titles, or raw audio. */
internal data class FingerprintKey(
    val scope: String,
    val series: String,
    val episode: Int,
    val source: String,
    val audioOrdinal: Int,
    val tail: Boolean,
)

internal data class FingerprintWindow(
    val key: FingerprintKey,
    val durationMs: Long,
    val offset: Double,
    val points: IntArray,
    val createdAtMs: Long,
    val anchor: ChromaprintMatcher.Match? = null,
) {
    fun valid(): Boolean = key.episode in 1..100_000 && key.audioOrdinal in 0..31 &&
        listOf(key.scope, key.series, key.source).all { it.matches(Regex("[a-f0-9]{64}")) } &&
        durationMs in 600_000L..86_400_000L && offset.isFinite() && offset >= 0.0 &&
        offset < durationMs / 1000.0 && points.size in 120..ChromaprintMatcher.MAX_POINTS &&
        offset + points.size * ChromaprintMatcher.POINT_SECONDS <= durationMs / 1000.0 + 1.0 &&
        createdAtMs > 0 && (anchor == null || (
            anchor.start.isFinite() && anchor.end.isFinite() &&
                anchor.start >= offset && anchor.end > anchor.start &&
                anchor.end <= durationMs / 1000.0
            ))
}

/** A single bounded LRU-like store, even across profiles; stale data is never read. */
internal class FingerprintCache(
    private val load: () -> String?,
    private val save: (String?) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Synchronized
    fun exact(key: FingerprintKey, durationMs: Long): FingerprintWindow? =
        read().firstOrNull { it.key == key && abs(it.durationMs - durationMs) <= 1_000 }

    @Synchronized
    fun neighbors(key: FingerprintKey): List<FingerprintWindow> =
        read().filter {
            it.key.scope == key.scope && it.key.series == key.series && it.key.tail == key.tail &&
                it.key.audioOrdinal == key.audioOrdinal && it.key.episode != key.episode &&
                it.key.source != key.source && abs(it.key.episode - key.episode) <= 3
        }.sortedWith(compareBy<FingerprintWindow> { abs(it.key.episode - key.episode) }
            .thenByDescending { it.anchor != null }.thenByDescending { it.createdAtMs })
            .distinctBy { it.key.episode }.distinctBy { it.key.source }.take(4)

    @Synchronized
    fun exportable(scope: String): List<FingerprintWindow> =
        read().filter { it.key.scope == scope }.take(PortableFingerprintTransfer.MAX_WINDOWS)

    @Synchronized
    fun put(window: FingerprintWindow, stillCurrent: () -> Boolean) {
        if (!window.valid() || !stillCurrent()) return
        val entries = (listOf(window) + read().filterNot { it.key == window.key }).take(MAX_ENTRIES)
        if (!stillCurrent()) return
        try {
            save(FingerprintCacheCodec.encode(entries))
        } catch (_: IOException) {
            // Cache failure must never affect playback.
        } catch (_: SecurityException) {
        }
    }

    @Synchronized
    fun removeScope(scope: String) {
        try {
            val remaining = read().filterNot { it.key.scope == scope }
            save(remaining.takeIf { it.isNotEmpty() }?.let(FingerprintCacheCodec::encode))
        } catch (_: IOException) {
        } catch (_: SecurityException) {
        }
    }

    private fun read(): List<FingerprintWindow> = try {
        val now = clock()
        FingerprintCacheCodec.decode(load()).filter {
            it.createdAtMs <= now && now - it.createdAtMs <= MAX_AGE_MS
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: SecurityException) {
        emptyList()
    }

    companion object {
        const val MAX_ENTRIES = 64
        const val MAX_AGE_MS = 90L * 24 * 60 * 60 * 1000
    }
}

internal object FingerprintCacheCodec {
    private const val VERSION = 1
    private const val MAX_PAYLOAD_LENGTH = 1_200_000

    fun encode(windows: List<FingerprintWindow>): String {
        require(windows.size <= FingerprintCache.MAX_ENTRIES && windows.all(FingerprintWindow::valid))
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            out.writeInt(windows.size)
            windows.forEach { write(out, it) }
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray())
    }

    fun decode(value: String?): List<FingerprintWindow> {
        if (value == null || value.length > MAX_PAYLOAD_LENGTH) return emptyList()
        return try {
            DataInputStream(ByteArrayInputStream(Base64.getDecoder().decode(value))).use { input ->
                if (input.readInt() != VERSION) return emptyList()
                val count = input.readInt()
                if (count !in 0..FingerprintCache.MAX_ENTRIES) return emptyList()
                val windows = List(count) { read(input) ?: return emptyList() }
                windows.takeIf { input.read() == -1 }.orEmpty()
            }
        } catch (_: IOException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private fun write(out: DataOutputStream, window: FingerprintWindow) {
        val key = window.key
        out.writeUTF(key.scope)
        out.writeUTF(key.series)
        out.writeUTF(key.source)
        out.writeInt(key.episode)
        out.writeInt(key.audioOrdinal)
        out.writeBoolean(key.tail)
        out.writeLong(window.durationMs)
        out.writeDouble(window.offset)
        out.writeLong(window.createdAtMs)
        out.writeBoolean(window.anchor != null)
        window.anchor?.let { out.writeDouble(it.start); out.writeDouble(it.end) }
        out.writeInt(window.points.size)
        window.points.forEach(out::writeInt)
    }

    private fun read(input: DataInputStream): FingerprintWindow? {
        val scope = input.readUTF()
        val series = input.readUTF()
        val source = input.readUTF()
        val episode = input.readInt()
        val ordinal = input.readInt()
        val tail = input.readBoolean()
        val duration = input.readLong()
        val offset = input.readDouble()
        val created = input.readLong()
        val anchor = if (input.readBoolean()) ChromaprintMatcher.Match(input.readDouble(), input.readDouble()) else null
        val count = input.readInt()
        if (count !in 120..ChromaprintMatcher.MAX_POINTS) return null
        return FingerprintWindow(
            FingerprintKey(scope, series, episode, source, ordinal, tail), duration, offset,
            IntArray(count) { input.readInt() }, created, anchor,
        ).takeIf(FingerprintWindow::valid)
    }
}

internal fun fingerprintDigest(vararg values: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (value in values) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
    }
    return java.util.HexFormat.of().formatHex(digest.digest())
}
