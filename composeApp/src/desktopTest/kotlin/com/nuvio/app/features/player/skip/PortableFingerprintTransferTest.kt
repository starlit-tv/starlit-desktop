package com.nuvio.app.features.player.skip

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PortableFingerprintTransferTest {
    private val now = 1_800_000_000_000L
    private val scope = identity()
    private val series = fingerprintDigest("series-v1", "synthetic-series", "1")
    private val step = ChromaprintMatcher.POINT_SECONDS
    private val theme = points(6, 480)

    @Test
    fun encryptedFileRoundTripCanSuggestManualSkipOnlyAfterLocalMatch() {
        val reference = window(1, points(1, 150) + theme + points(2, 400),
            ChromaprintMatcher.Match(150 * step, 630 * step))
        val current = window(2, points(3, 100) + theme + points(4, 400))
        val exported = assertNotNull(PortableFingerprintTransfer.encrypt(scope, listOf(reference), now))
        val file = Files.createTempFile("starlit-reference-test-", ".json")
        val payload = try {
            Files.write(file, exported.file)
            assertNotNull(PortableFingerprintTransfer.decrypt(readFingerprintTransferFile(file.toFile()), exported.key, scope, now))
        } finally { Files.deleteIfExists(file) }
        val decoded = payload.windows.single()
        assertContentEquals(reference.points, decoded.points)
        assertNull(decoded.anchor)
        assertNotEquals(reference.key.source, decoded.key.source)
        val imported = ImportedFingerprintReferences { now }
        assertEquals(1, imported.merge(scope, payload))
        assertTrue(imported.neighbors(reference.key).isEmpty()) // never a same-episode hit
        val match = assertNotNull(resolveWithImportedReferences(current, emptyList(), imported.neighbors(current.key)))
        assertEquals(LOCAL_FINGERPRINT_PROVIDER, match.provider)
        assertFalse(match.shouldAutoSkip(AutoSkipSegmentType.entries.toSet()))
        assertTrue(match.startTime > 100 * step)
        assertTrue(match.endTime < 580 * step)
        assertNull(resolveWithImportedReferences(window(2, points(9, 1000)), emptyList(), imported.neighbors(current.key)))
    }

    @Test
    fun stableServerAndVerifiedAccountScopeIsRequired() {
        assertEquals(scope, identity(server = "https://example.invalid/"))
        assertNotEquals(scope, identity(server = "https://other.invalid"))
        assertNotEquals(scope, identity(account = "other", owner = "other"))
        assertNotEquals(scope, identity(profile = "replacement"))
        assertNotEquals(scope, identity(created = "new-profile"))
        assertNull(scopeOrNull(anonymous = true))
        assertNull(scopeOrNull(owner = "other"))
        assertNull(scopeOrNull(profile = ""))
        assertNull(scopeOrNull(created = ""))
        assertNull(scopeOrNull(server = ""))
        assertNotEquals(scope, scopeOrNull(anonymous = true, portable = false))
        assertNotEquals(scope, scopeOrNull(owner = "other", portable = false))
        val export = assertNotNull(PortableFingerprintTransfer.encrypt(scope, listOf(window(1, theme)), now))
        assertNull(PortableFingerprintTransfer.decrypt(export.file, export.key, identity(server = "https://other.invalid"), now))
        assertNull(PortableFingerprintTransfer.decrypt(export.file, export.key, identity(profile = "replacement"), now))
    }

    @Test
    fun wrongKeysCorruptionVersionAlgorithmAndOversizeFailClosed() {
        val export = assertNotNull(PortableFingerprintTransfer.encrypt(scope, listOf(window(1, theme)), now))
        val another = assertNotNull(PortableFingerprintTransfer.encrypt(scope, listOf(window(1, theme)), now))
        assertNotEquals(export.key, another.key)
        assertNull(PortableFingerprintTransfer.decrypt(export.file, another.key, scope, now))
        assertNull(PortableFingerprintTransfer.decrypt(export.file, "A".repeat(42), scope, now))
        val corrupt = export.file.copyOf().apply { this[lastIndex - 4] = '!'.code.toByte() }
        assertNull(PortableFingerprintTransfer.decrypt(corrupt, export.key, scope, now))
        for (offset in listOf(0, 4, 8, 12)) {
            val mismatched = modifyAuthenticatedPlaintext(export) { ByteBuffer.wrap(it).putInt(offset, 99) }
            assertNull(PortableFingerprintTransfer.decrypt(mismatched, export.key, scope, now))
        }
        val oversized = ByteArray(PortableFingerprintTransfer.MAX_FILE_BYTES + 1)
        assertNull(PortableFingerprintTransfer.decrypt(oversized, export.key, scope, now))
        val file = Files.createTempFile("starlit-reference-oversize-", ".json")
        try {
            Files.write(file, oversized)
            assertFailsWith<IOException> { readFingerprintTransferFile(file.toFile()) }
        } finally { Files.deleteIfExists(file) }
    }

    @Test
    fun staleFutureReplayAndCancelledImportsAreRejectedOrIdempotent() {
        val old = window(1, theme).copy(createdAtMs = now - FingerprintCache.MAX_AGE_MS - 1)
        assertNull(PortableFingerprintTransfer.encrypt(scope, listOf(old), now))
        val export = assertNotNull(PortableFingerprintTransfer.encrypt(scope, listOf(window(1, theme)), now))
        assertNull(PortableFingerprintTransfer.decrypt(export.file, export.key, scope, now - 1))
        assertNull(PortableFingerprintTransfer.decrypt(export.file, export.key, scope,
            now + PortableFingerprintTransfer.MAX_TRANSFER_AGE_MS + 1))
        val payload = assertNotNull(PortableFingerprintTransfer.decrypt(export.file, export.key, scope, now))
        var clock = now
        val imported = ImportedFingerprintReferences { clock }
        assertNull(imported.merge(scope, payload) { false })
        assertTrue(imported.neighbors(window(2, theme).key).isEmpty())
        assertEquals(1, imported.merge(scope, payload))
        assertEquals(0, imported.merge(scope, payload))
        val newCiphertext = assertNotNull(PortableFingerprintTransfer.encrypt(scope, listOf(window(1, theme)), now))
        assertEquals(0, imported.merge(scope,
            assertNotNull(PortableFingerprintTransfer.decrypt(newCiphertext.file, newCiphertext.key, scope, now))))
        clock += FingerprintCache.MAX_AGE_MS + 1
        assertTrue(imported.neighbors(window(2, theme).key).isEmpty())
        assertNull(imported.merge(scope, payload))
    }

    @Test
    fun importedReferencesNeverAlterTrustedLocalResultOrCrossProfileBoundary() {
        val current = window(3, points(1, 120) + theme + points(2, 400))
        val local = listOf(
            window(2, points(3, 240) + theme + points(4, 400), ChromaprintMatcher.Match(240 * step, 720 * step)),
            window(4, points(5, 80) + theme + points(8, 400), ChromaprintMatcher.Match(80 * step, 560 * step)),
        )
        val expected = assertNotNull(FingerprintConsensus.resolve(current, local))
        assertEquals(LOCAL_FINGERPRINT_CONFIRMED_PROVIDER, expected.provider)
        val injected = window(1, theme, ChromaprintMatcher.Match(0.0, 480 * step))
        assertEquals(expected, resolveWithImportedReferences(current, local, listOf(injected)))
        val imported = ImportedFingerprintReferences { now }
        val export = assertNotNull(PortableFingerprintTransfer.encrypt(scope, listOf(local.first()), now))
        val payload = assertNotNull(PortableFingerprintTransfer.decrypt(export.file, export.key, scope, now))
        val otherScope = identity(profile = "other-profile")
        assertNull(imported.merge(otherScope, payload))
        assertEquals(1, imported.merge(scope, payload))
        assertTrue(imported.neighbors(current.key.copy(scope = otherScope)).isEmpty())
        assertTrue(imported.neighbors(current.key).isEmpty())
        assertEquals(1, imported.merge(scope, payload))
        imported.clear()
        assertTrue(imported.neighbors(current.key).isEmpty())
    }

    @Test
    fun exportIsLimitedToRecentLocalWindowsForTheSelectedScope() {
        var stored: String? = null
        val cache = FingerprintCache({ stored }, { stored = it }, { now })
        for (episode in 1..25) cache.put(window(episode, theme)) { true }
        cache.put(window(26, theme).copy(key = window(26, theme).key.copy(scope = identity(profile = "other")))) { true }
        val windows = cache.exportable(scope)
        assertEquals(PortableFingerprintTransfer.MAX_WINDOWS, windows.size)
        assertTrue(windows.all { it.key.scope == scope })
        val export = assertNotNull(PortableFingerprintTransfer.encrypt(scope, windows, now))
        assertTrue(export.file.size <= PortableFingerprintTransfer.MAX_FILE_BYTES)
        assertEquals(PortableFingerprintTransfer.MAX_WINDOWS,
            assertNotNull(PortableFingerprintTransfer.decrypt(export.file, export.key, scope, now)).windows.size)
    }

    private fun window(episode: Int, points: IntArray, anchor: ChromaprintMatcher.Match? = null) =
        FingerprintWindow(FingerprintKey(scope, series, episode, fingerprintDigest("local-edition", episode.toString()), 0, false),
            1_200_000L, 0.0, points, now, anchor)

    private fun identity(server: String = "https://example.invalid", account: String = "account",
                         owner: String = account, profile: String = "profile", created: String = "created") =
        assertNotNull(scopeOrNull(server, account, owner, profile, created))

    private fun scopeOrNull(server: String = "https://example.invalid", account: String = "account",
                            owner: String = account, profile: String = "profile", created: String = "created",
                            anonymous: Boolean = false, portable: Boolean = true) =
        fingerprintProfileIdentity(server, account, anonymous, 1, owner, profile, created, portable)

    private fun points(seed: Int, count: Int) = Random(seed).let { rng -> IntArray(count) { rng.nextInt() } }

    private fun modifyAuthenticatedPlaintext(export: PortableFingerprintTransfer.Export, edit: (ByteArray) -> Unit): ByteArray {
        val prefix = "{\"format\":\"starlit-fingerprint-transfer-v1\",\"ciphertext\":\""
        val bytes = Base64.getDecoder().decode(export.file.decodeToString().removePrefix(prefix).removeSuffix("\"}"))
        val key = SecretKeySpec(Base64.getUrlDecoder().decode(export.key), "AES")
        fun cipher(mode: Int, nonce: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, nonce))
            updateAAD(prefix.encodeToByteArray())
        }
        val plaintext = cipher(Cipher.DECRYPT_MODE, bytes.copyOfRange(0, 12)).doFinal(bytes, 12, bytes.size - 12)
        edit(plaintext)
        val nonce = ByteArray(12).also(SecureRandom()::nextBytes)
        val encrypted = cipher(Cipher.ENCRYPT_MODE, nonce).doFinal(plaintext)
        return (prefix + Base64.getEncoder().encodeToString(nonce + encrypted) + "\"}").encodeToByteArray()
    }
}
