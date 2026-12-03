package com.nuvio.app.features.player.skip

import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.p2p.P2pStreamingState
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI

internal class StarlitCachedFingerprintSource internal constructor(
    private val url: URI,
    override val size: Long,
    override val identity: String,
    private val active: () -> Boolean,
) : FingerprintRangeSource {
    override val permitsAutomatic = false
    private var prepared: ByteArray? = null
    private var preparedStart = -1L
    @Volatile private var closed = false

    override fun availableEnd(start: Long, end: Long): Long? {
        prepared = null
        if (closed || !active() || start !in 0 until size || end !in start until size) return null
        val limit = start + minOf(end - start, MAX_READ - 1L)
        val connection = connect(URI(url.toString() + "/cache"), "GET")
        return try {
            connection.setRequestProperty("Range", "bytes=$start-$limit")
            if (connection.responseCode != 206) return null
            val range = CONTENT_RANGE.matchEntire(connection.getHeaderField("Content-Range") ?: "") ?: return null
            val from = range.groupValues[1].toLongOrNull() ?: return null
            val last = range.groupValues[2].toLongOrNull() ?: return null
            val total = range.groupValues[3].toLongOrNull() ?: return null
            if (from != start || last !in start..limit || total != size) return null
            val count = (last - start + 1).toInt()
            if (connection.contentLengthLong != count.toLong()) return null
            val data = connection.inputStream.use { it.readNBytes(count + 1) }
            if (data.size != count || closed || !active()) return null
            prepared = data
            preparedStart = start
            last
        } catch (_: IOException) { null } finally { connection.disconnect() }
    }

    override fun copy(start: Long, end: Long, output: OutputStream) {
        val data = prepared
        prepared = null
        if (closed || !active() || data == null || start != preparedStart || end - start + 1 != data.size.toLong()) {
            throw IOException("Cached torrent range is no longer available")
        }
        output.write(data)
    }

    override fun close() { closed = true; prepared = null }

    companion object {
        private const val MAX_READ = 1024 * 1024
        private val CONTENT_RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
        private val TOKEN_PATH = Regex("/stream/[a-f0-9]{64}")

        private fun connect(uri: URI, method: String): HttpURLConnection = (uri.toURL().openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 1500
            readTimeout = 3500
            requestMethod = method
            setRequestProperty("Accept-Encoding", "identity")
        }

        fun open(sourceUrl: String, hash: String): StarlitCachedFingerprintSource? {
            val state = P2pStreamingEngine.state.value as? P2pStreamingState.Streaming ?: return null
            val request = state.request ?: return null
            if (state.localUrl != sourceUrl || !request.infoHash.equals(hash, true)) return null
            val uri = runCatching { URI(sourceUrl) }.getOrNull() ?: return null
            if (uri.scheme != "http" || uri.host != "127.0.0.1" || uri.port !in 1..65535 ||
                uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null || !TOKEN_PATH.matches(uri.rawPath)) return null
            val connection = connect(uri, "HEAD")
            val size = try { if (connection.responseCode == 200) connection.contentLengthLong else -1L }
                catch (_: IOException) { -1L } finally { connection.disconnect() }
            if (size <= 0L) return null
            val fileIdentity = state.selectedFileIndex?.toString() ?: uri.rawPath
            val identity = fingerprintDigest("starlit-cache-v1", hash.lowercase(), fileIdentity, size.toString())
            return StarlitCachedFingerprintSource(uri, size, identity) {
                val current = P2pStreamingEngine.state.value as? P2pStreamingState.Streaming
                current != null && current.localUrl == sourceUrl && current.request?.infoHash.equals(hash, true)
            }
        }
    }
}
