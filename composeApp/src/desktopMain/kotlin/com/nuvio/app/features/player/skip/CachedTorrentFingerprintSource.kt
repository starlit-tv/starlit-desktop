package com.nuvio.app.features.player.skip

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.p2p.P2pStreamingState
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import kotlinx.serialization.json.*

/** Read only existing complete disk-cache pieces; never make a second torrent reader. */
internal class CachedTorrentFingerprintSource(
    private val directory: Path,
    private val pieceLength: Long,
    private val fileOffset: Long,
    override val size: Long,
    private val completePieces: Map<Int, Long>,
    override val identity: String,
    private val active: () -> Boolean,
) : FingerprintRangeSource {
    override val permitsAutomatic = false
    override fun close() = Unit

    override fun availableEnd(start: Long, end: Long): Long? {
        if (!active() || start !in 0 until size || end !in start until size) return null
        var position = fileOffset + start
        val last = fileOffset + end
        while (position <= last) {
            val index = (position / pieceLength).toInt()
            val length = completePieces[index] ?: break
            val within = position % pieceLength
            if (within >= length || !validPiece(index, length)) break
            position += minOf(last - position + 1, length - within)
        }
        return (position - fileOffset - 1).takeIf { it >= start }
    }

    override fun copy(start: Long, end: Long, output: OutputStream) {
        if (start !in 0 until size || end !in start until size) throw IOException("Invalid cache range")
        var absolute = fileOffset + start
        val limit = fileOffset + end
        val buffer = ByteArray(32 * 1024)
        while (absolute <= limit) {
            if (!active()) throw IOException("Torrent changed")
            val index = (absolute / pieceLength).toInt()
            val length = completePieces[index] ?: throw IOException("Uncached piece")
            val offset = absolute % pieceLength
            if (offset >= length || !validPiece(index, length)) throw IOException("Piece evicted")
            val path = directory.resolve(index.toString())
            FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
                if (channel.size() != length) throw IOException("Piece changed")
                channel.position(offset)
                var left = minOf(limit - absolute + 1, length - offset)
                while (left > 0) {
                    if (!active()) throw IOException("Torrent changed")
                    val read = channel.read(ByteBuffer.wrap(buffer, 0, minOf(left, buffer.size.toLong()).toInt()))
                    if (read <= 0) throw IOException("Incomplete cached piece")
                    output.write(buffer, 0, read)
                    left -= read
                    absolute += read
                }
            }
        }
    }

    private fun validPiece(index: Int, length: Long): Boolean {
        if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(directory.parent)) return false
        val path = directory.resolve(index.toString())
        return Files.isRegularFile(path, NOFOLLOW_LINKS) && try {
            Files.size(path) == length
        } catch (_: IOException) { false }
    }

    companion object {
        fun open(sourceUrl: String, hash: String): CachedTorrentFingerprintSource? {
            val state = P2pStreamingEngine.state.value as? P2pStreamingState.Streaming ?: return null
            if (state.localUrl != sourceUrl || !state.request?.infoHash.equals(hash, true)) return null
            val canonicalHash = hash.lowercase().takeIf { it.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}")) } ?: return null
            val uri = try { URI(sourceUrl) } catch (_: Exception) { return null }
            if (uri.scheme != "http" || uri.host != "127.0.0.1" || uri.port !in 1..65535) return null
            val fileIndex = uri.rawQuery.orEmpty().split('&').singleOrNull { it.startsWith("index=") }
                ?.substringAfter('=')?.toIntOrNull()?.takeIf { it > 0 } ?: return null
            val stats = readCache(uri.port, canonicalHash) ?: return null
            val directory = DesktopStorage.cacheDir.resolve("torrents").resolve(canonicalHash)
            if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return null
            return try {
                fromSnapshot(stats, canonicalHash, fileIndex, directory) {
                    val current = P2pStreamingEngine.state.value as? P2pStreamingState.Streaming
                    current?.localUrl == sourceUrl && current.request?.infoHash.equals(hash, true)
                }
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        internal fun fromSnapshot(
            stats: JsonObject, hash: String, fileIndex: Int, directory: Path, active: () -> Boolean,
        ): CachedTorrentFingerprintSource? {
            if (stats["Hash"]?.jsonPrimitive?.contentOrNull?.lowercase() != hash) return null
            val pieceLength = stats["PiecesLength"]?.jsonPrimitive?.longOrNull?.takeIf { it in 16_384..16_777_216 } ?: return null
            val torrent = stats["Torrent"] as? JsonObject ?: return null
            val total = torrent["torrent_size"]?.jsonPrimitive?.longOrNull?.takeIf { it in 1..(1L shl 45) } ?: return null
            val count = stats["PiecesCount"]?.jsonPrimitive?.intOrNull ?: return null
            if (count.toLong() != (total + pieceLength - 1) / pieceLength) return null
            val files = torrent["file_stats"] as? JsonArray ?: return null
            var offset = 0L
            var fileOffset = -1L
            var fileSize = 0L
            for ((i, raw) in files.withIndex()) {
                val file = raw as? JsonObject ?: return null
                if (file["id"]?.jsonPrimitive?.intOrNull != i + 1) return null
                val length = file["length"]?.jsonPrimitive?.longOrNull?.takeIf { it >= 0 && it <= total - offset } ?: return null
                if (i + 1 == fileIndex) {
                    fileOffset = offset
                    fileSize = length
                }
                offset += length
            }
            if (offset != total || fileOffset < 0 || fileSize <= 0) return null
            val rawPieces = stats["Pieces"] as? JsonObject ?: return null
            val pieces = rawPieces.entries.mapNotNull { (raw, value) ->
                val index = raw.toIntOrNull()?.takeIf { it in 0 until count } ?: return@mapNotNull null
                val item = value as? JsonObject ?: return@mapNotNull null
                val length = minOf(pieceLength, total - index * pieceLength)
                if (item["Completed"]?.jsonPrimitive?.booleanOrNull == true &&
                    item["Size"]?.jsonPrimitive?.longOrNull == length &&
                    // MatriX.142 reports the nominal piece length even for a shorter final piece.
                    item["Length"]?.jsonPrimitive?.longOrNull == pieceLength
                ) index to length else null
            }.toMap()
            return CachedTorrentFingerprintSource(directory, pieceLength, fileOffset, fileSize, pieces,
                fingerprintDigest("torrent-cache-v1", hash, fileIndex.toString(), fileSize.toString()), active)
        }

        private fun readCache(port: Int, hash: String): JsonObject? {
            val connection = URI("http://127.0.0.1:$port/cache").toURL().openConnection() as HttpURLConnection
            return try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 1_500
                connection.readTimeout = 1_500
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write("""{"action":"get","hash":"$hash"}""".toByteArray()) }
                if (connection.responseCode != 200) return null
                val body = connection.inputStream.use { it.readNBytes(2_000_001) }
                if (body.size > 2_000_000) return null
                Json.parseToJsonElement(body.decodeToString()) as? JsonObject
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } finally {
                connection.disconnect()
            }
        }
    }
}
