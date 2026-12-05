package com.nuvio.app.core.storage

import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DesktopCacheDirectoryTest {
    @Test
    fun usesDefaultOrExplicitCacheWhenAvailable() {
        val root = createTempDirectory("starlit-cache-test-")
        try {
            val default = root.resolve("default")
            assertEquals(default, resolveWritableDesktopCache(null, { default }))
            val override = root.resolve("override")
            assertEquals(override.resolve("Cache"), resolveWritableDesktopCache(override.toString(), { default }))
            assertTrue(Files.isDirectory(default))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun defaultFailureCreatesUniquePrivateCacheButExplicitFailureIsReported() {
        val root = createTempDirectory("starlit-cache-test-")
        try {
            val file = Files.createFile(root.resolve("blocked"))
            val first = resolveWritableDesktopCache(null, { file }, { root })
            val second = resolveWritableDesktopCache(null, { file }, { root })
            assertNotEquals(first, second)
            assertEquals(root, first.parent)
            assertTrue(first.fileName.toString().startsWith("starlit-cache-"))
            if (Files.getFileAttributeView(first, PosixFileAttributeView::class.java) != null) {
                assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(first))
            }
            assertFailsWith<IOException> {
                resolveWritableDesktopCache(file.toString(), { root }, { root })
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
