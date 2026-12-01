package com.nuvio.app.features.player.skip

import com.nuvio.app.core.ui.DesktopFileDialogs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files

internal class NoFingerprintReferences : Exception()

internal class SavedFingerprintTransfer(val name: String, val key: String)

internal suspend fun exportFingerprintFile(session: DesktopFingerprintScope.Session, title: String): SavedFingerprintTransfer? {
    val folder = DesktopFileDialogs.folder(title, "") ?: return null
    return withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val export = DesktopFingerprintScope.exportReferences(session) ?: throw NoFingerprintReferences()
        if (!session.current()) return@withContext null
        val path = Files.createTempFile(folder.toPath(), "starlit-skip-references-", ".json")
        var saved = false
        try {
            Files.write(path, export.file)
            currentCoroutineContext().ensureActive()
            if (!session.current()) return@withContext null
            saved = true
            SavedFingerprintTransfer(path.fileName.toString(), export.key)
        } finally {
            if (!saved) Files.deleteIfExists(path)
        }
    }
}

internal suspend fun importFingerprintFile(session: DesktopFingerprintScope.Session, key: String, title: String): Int? {
    val file = DesktopFileDialogs.json(title, save = false, overwrite = "") ?: return null
    return withContext(Dispatchers.IO) {
        val bytes = readFingerprintTransferFile(file)
        currentCoroutineContext().ensureActive()
        val job = currentCoroutineContext()[Job]
        DesktopFingerprintScope.importReferences(session, bytes, key) { job?.isActive != false } ?: throw IOException()
    }
}

internal fun readFingerprintTransferFile(file: File): ByteArray =
    file.inputStream().use { stream ->
        stream.readNBytes(PortableFingerprintTransfer.MAX_FILE_BYTES + 1).also {
            if (it.size > PortableFingerprintTransfer.MAX_FILE_BYTES) throw IOException()
        }
    }
