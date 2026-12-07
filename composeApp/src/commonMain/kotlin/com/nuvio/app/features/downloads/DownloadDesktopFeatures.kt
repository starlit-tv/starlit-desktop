package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import com.nuvio.app.features.details.MetaDetails
import kotlinx.coroutines.CoroutineDispatcher

internal expect object DownloadDesktopFeatures {
    /** Platform-supported pool for slow integrity scans outside the profile lock. */
    fun verificationDispatcher(): CoroutineDispatcher
    fun directory(): String?
    /** Apply the previous anonymous download folder only during an explicit settings import. */
    fun useImportedDirectory(path: String?)
    /** Repair known task paths by proof; discover additional identities only after explicit folder selection. */
    fun reconcileKnownDownloads(
        items: List<DownloadItem>, path: String?, includeDiscovered: Boolean,
        verifyActive: () -> Boolean = { true },
    ): List<DownloadItem>
    fun remove(item: DownloadItem, idle: Boolean)
    suspend fun removeVerified(item: DownloadItem, expectedProfileId: Int): Boolean
    /** How many queued downloads may transfer at the same time. */
    fun parallelDownloads(): Int
    /** Changes [parallelDownloads]; lowering it lets transfers already running finish. */
    fun setParallelDownloads(count: Int)
}

/** Choices for how many episodes download at once; a few keep the connection busy when one source slows. */
internal val ParallelDownloadChoices = 1..5
internal const val DefaultParallelDownloads = 3
@Composable internal expect fun DownloadManagementControls()
@Composable internal expect fun BatchDownloadAction(meta: MetaDetails, initialSeason: Int)
