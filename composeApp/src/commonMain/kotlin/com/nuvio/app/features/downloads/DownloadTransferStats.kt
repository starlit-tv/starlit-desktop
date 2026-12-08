package com.nuvio.app.features.downloads

/** Live swarm figures for one P2P download, read from the torrent engine that is transferring it. */
internal data class DownloadTransferStats(
    val downloadBytesPerSecond: Long,
    val uploadBytesPerSecond: Long,
    /** Connected peers, seeds included. */
    val connectedPeers: Int,
    /** Connected peers that already have the whole torrent. */
    val seeds: Int,
    /** Connected peers that are sending data right now. */
    val sendingPeers: Int,
    /** Every peer the swarm has told the engine about, connected or not. */
    val knownPeers: Int,
    /** Bytes uploaded to other peers since this torrent's engine started. */
    val uploadedBytes: Long,
    val files: List<DownloadTransferFile>,
)

internal data class DownloadTransferFile(val id: Int, val path: String, val bytes: Long)

internal expect object DownloadTransferInspector {
    /**
     * Stats for [item] while its torrent engine is running. Null for direct links and for torrents
     * that are queued, paused, finished or still starting. Reading never starts or wakes an engine.
     */
    suspend fun stats(item: DownloadItem): DownloadTransferStats?
}

/**
 * Whether [file] is the one this download saves, by the file name recorded when it was chosen.
 * The add-on's file index is torrent-metadata order, not the engine's ID, so it is never compared.
 */
internal fun DownloadItem.isTransferFile(file: DownloadTransferFile): Boolean {
    val name = torrentFilename?.trim()?.replace('\\', '/')?.trimStart('/')?.takeIf { it.isNotBlank() } ?: return false
    val path = file.path.replace('\\', '/').trimStart('/')
    return path.equals(name, ignoreCase = true) || path.endsWith("/$name", ignoreCase = true) ||
        ('/' !in name && path.substringAfterLast('/').equals(name, ignoreCase = true))
}
