package com.nuvio.app.features.player.skip

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FingerprintRuntimeResolverTest {
    @Test
    fun requiresBothExecutablesFromOneDirectory() {
        Files.createTempDirectory("fingerprint-pair").toFile().let { directory ->
            try {
                val ffmpeg = File(directory, "ffmpeg.exe").apply { writeText("fixture"); setExecutable(true) }
                assertNull(FingerprintRuntimeResolver.pair(directory, windows = true))
                File(directory, "ffprobe.exe").apply { writeText("fixture"); setExecutable(true) }
                assertNotNull(FingerprintRuntimeResolver.pair(directory, windows = true))
                ffmpeg.delete()
                assertNull(FingerprintRuntimeResolver.pair(directory, windows = true))
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun rejectsRelativePathEntriesAndNeverUsesInvalidBundleAsFallback() {
        val root = Files.createTempDirectory("fingerprint-path").toFile()
        try {
            val bundle = File(root, "bundle").apply { mkdir() }
            val external = File(root, "external").apply { mkdir() }
            val path = listOf("", "relative", bundle.absolutePath, external.absolutePath, external.absolutePath)
                .joinToString(File.pathSeparator)
            assertEquals(listOf(external.canonicalFile), FingerprintRuntimeResolver.pathDirectories(path, bundle).toList())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun bundledFilesMustMatchThePinnedManifestWithoutExtraLibraries() {
        val directory = Files.createTempDirectory("fingerprint-manifest").toFile()
        try {
            val payload = "verified synthetic binary".toByteArray()
            val runtime = File(directory, "ffmpeg.exe").apply { writeBytes(payload) }
            val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload))
            val hashes = mapOf(runtime.name to digest)
            File(directory, "PROVENANCE.txt").writeText("fixture")
            assertTrue(FingerprintRuntimeResolver.verifyFiles(directory, hashes))
            val injected = File(directory, "unexpected.dll").apply { writeText("fixture") }
            assertFalse(FingerprintRuntimeResolver.verifyFiles(directory, hashes))
            injected.delete()
            runtime.writeText("modified")
            assertFalse(FingerprintRuntimeResolver.verifyFiles(directory, hashes))
            runtime.delete()
            assertFalse(FingerprintRuntimeResolver.verifyFiles(directory, hashes))
        } finally {
            directory.deleteRecursively()
        }
    }
}
