package com.nuvio.app.core.storage

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

/**
 * An explicitly configured data directory must fail visibly rather than silently
 * storing data somewhere else. For the default cache, use a unique private
 * temporary directory if the normal location cannot be used.
 */
internal fun resolveWritableDesktopCache(
    dataDirOverride: String?,
    defaultCache: () -> Path,
    temporaryRoot: () -> Path = { Paths.get(System.getProperty("java.io.tmpdir")) },
): Path {
    if (dataDirOverride != null) {
        return prepareCacheDirectory(Paths.get(dataDirOverride).resolve("Cache"))
    }
    return try {
        prepareCacheDirectory(defaultCache())
    } catch (failure: IOException) {
        createPrivateTemporaryCache(temporaryRoot())
    } catch (failure: SecurityException) {
        createPrivateTemporaryCache(temporaryRoot())
    }
}

private fun prepareCacheDirectory(directory: Path): Path {
    Files.createDirectories(directory)
    if (!Files.isWritable(directory)) throw IOException("Cache directory is not writable")
    return directory
}

private fun createPrivateTemporaryCache(root: Path): Path {
    val permissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
    return if (Files.getFileAttributeView(root, PosixFileAttributeView::class.java) != null) {
        Files.createTempDirectory(root, "starlit-cache-", permissions)
    } else {
        Files.createTempDirectory(root, "starlit-cache-")
    }
}
