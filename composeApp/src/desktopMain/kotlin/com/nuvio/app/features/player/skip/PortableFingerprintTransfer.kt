package com.nuvio.app.features.player.skip

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Deliberately excludes source identity, titles, URLs and trusted timestamp anchors. */
internal object PortableFingerprintTransfer {
    const val MAX_FILE_BYTES = 256 * 1024
    const val MAX_WINDOWS = 12
    const val MAX_TRANSFER_AGE_MS = 24L * 60 * 60 * 1000
    private const val VERSION = 1
    private const val ALGORITHM = 1
    private const val HOP = 1365
    private const val SAMPLE_RATE = 11025
    private const val NONCE_BYTES = 12
    private const val KEY_BYTES = 32
    private const val PREFIX = "{\"format\":\"starlit-fingerprint-transfer-v1\",\"ciphertext\":\""
    private const val SUFFIX = "\"}"
    private val random = SecureRandom()
    private val urlEncoder = Base64.getUrlEncoder().withoutPadding()
    private val digestPattern = Regex("[a-f0-9]{64}")
    private val keyPattern = Regex("[A-Za-z0-9_-]{43}")

    class Export(val file: ByteArray, val key: String)
    data class Import(val id: String, val scope: String, val issuedAt: Long, val windows: List<FingerprintWindow>)

    fun encrypt(scope: String, windows: List<FingerprintWindow>, now: Long): Export? {
        val selected = windows.filter {
            it.key.scope == scope && it.valid() && fresh(it.createdAtMs, now)
        }.take(MAX_WINDOWS)
        if (!digestPattern.matches(scope) || selected.isEmpty()) return null
        val key = randomBytes(KEY_BYTES)
        val nonce = randomBytes(NONCE_BYTES)
        val plaintext = encode(scope, selected, now)
        return try {
            val encrypted = cipher(Cipher.ENCRYPT_MODE, key, nonce).doFinal(plaintext)
            val file = (PREFIX + Base64.getEncoder().encodeToString(nonce + encrypted) + SUFFIX).encodeToByteArray()
            check(file.size <= MAX_FILE_BYTES)
            Export(file, urlEncoder.encodeToString(key))
        } finally {
            key.fill(0)
            plaintext.fill(0)
        }
    }

    fun decrypt(file: ByteArray, transferKey: String, scope: String, now: Long): Import? {
        if (file.size !in 1..MAX_FILE_BYTES || !digestPattern.matches(scope) ||
            !keyPattern.matches(transferKey)) return null
        val envelope = file.decodeToString()
        if (!envelope.startsWith(PREFIX) || !envelope.endsWith(SUFFIX)) return null
        val key = Base64.getUrlDecoder().decode(transferKey)
        if (key.size != KEY_BYTES || urlEncoder.encodeToString(key) != transferKey) {
            key.fill(0)
            return null
        }
        return try {
            val bytes = Base64.getDecoder().decode(envelope.substring(PREFIX.length, envelope.length - SUFFIX.length))
            if (bytes.size <= NONCE_BYTES + 16) return null
            val nonce = bytes.copyOfRange(0, NONCE_BYTES)
            val plaintext = cipher(Cipher.DECRYPT_MODE, key, nonce).doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES)
            try {
                decode(plaintext, scope, now)?.let { (issuedAt, windows) ->
                    Import(hexDigest(bytes), scope, issuedAt, windows)
                }
            } finally { plaintext.fill(0) }
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } finally { key.fill(0) }
    }

    private fun encode(scope: String, windows: List<FingerprintWindow>, now: Long): ByteArray =
        ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { out ->
                out.writeInt(VERSION)
                out.writeInt(ALGORITHM)
                out.writeInt(HOP)
                out.writeInt(SAMPLE_RATE)
                out.writeLong(now)
                out.writeUTF(scope)
                out.writeInt(windows.size)
                windows.forEach { writeWindow(out, it) }
            }
        }.toByteArray()

    private fun decode(bytes: ByteArray, scope: String, now: Long): Pair<Long, List<FingerprintWindow>>? =
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            if (input.readInt() != VERSION || input.readInt() != ALGORITHM ||
                input.readInt() != HOP || input.readInt() != SAMPLE_RATE) return null
            val issuedAt = input.readLong()
            if (issuedAt !in 1..now || now - issuedAt > MAX_TRANSFER_AGE_MS ||
                input.readUTF() != scope) return null
            val count = input.readInt()
            if (count !in 1..MAX_WINDOWS) return null
            val windows = List(count) { readWindow(input, scope, issuedAt, now) ?: return null }
            if (input.read() != -1) return null
            issuedAt to windows
        }

    private fun writeWindow(out: DataOutputStream, window: FingerprintWindow) {
        out.writeUTF(window.key.series)
        out.writeInt(window.key.episode)
        out.writeInt(window.key.audioOrdinal)
        out.writeBoolean(window.key.tail)
        out.writeLong(window.durationMs)
        out.writeDouble(window.offset)
        out.writeLong(window.createdAtMs)
        out.writeInt(window.points.size)
        window.points.forEach(out::writeInt)
    }

    private fun readWindow(input: DataInputStream, scope: String, issuedAt: Long, now: Long): FingerprintWindow? {
        val series = input.readUTF()
        val episode = input.readInt()
        val ordinal = input.readInt()
        val tail = input.readUnsignedByte()
        val duration = input.readLong()
        val offset = input.readDouble()
        val created = input.readLong()
        val count = input.readInt()
        if (tail !in 0..1 || count !in 120..ChromaprintMatcher.MAX_POINTS ||
            created > issuedAt || !fresh(created, now)) return null
        val points = IntArray(count) { input.readInt() }
        // Content digest is for deduplication only, never a trusted edition identity.
        val pointBytes = java.nio.ByteBuffer.allocate(count * Int.SIZE_BYTES)
        points.forEach(pointBytes::putInt)
        val key = FingerprintKey(scope, series, episode, hexDigest(pointBytes.array()), ordinal, tail == 1)
        return FingerprintWindow(key, duration, offset, points, created).takeIf(FingerprintWindow::valid)
    }

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(PREFIX.encodeToByteArray())
        }

    private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)

    private fun hexDigest(bytes: ByteArray) =
        java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    internal fun fresh(created: Long, now: Long): Boolean =
        created in 1..now && now - created <= FingerprintCache.MAX_AGE_MS
}
