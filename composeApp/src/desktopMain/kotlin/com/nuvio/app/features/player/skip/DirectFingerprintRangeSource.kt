package com.nuvio.app.features.player.skip

import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Scan only the actual selected direct HTTP media resource. Signed URLs and
 * provider headers stay in this process; redirects and changing editions fail closed.
 */
internal class DirectFingerprintRangeSource private constructor(
    private val uri: URI,
    private val headers: Map<String, String>,
    private val etag: String,
    override val size: Long,
) : FingerprintRangeSource {
    private val closed = AtomicBoolean()
    private val connection = AtomicReference<HttpURLConnection?>()
    override val identity = fingerprintDigest("http-edition-v1", uri.toASCIIString(), etag, size.toString())
    // The independently read HTTP entity is not cryptographic proof of the active
    // player's exact edition, so these inferred markers always remain manual.
    override val permitsAutomatic = false

    override fun availableEnd(start: Long, end: Long): Long? =
        end.takeIf { !closed.get() && start in 0 until size && it in start until size }

    override fun copy(start: Long, end: Long, output: OutputStream) {
        if (closed.get()) throw IOException("Scan closed")
        val request = connect(uri, headers, start, end, etag)
        connection.set(request)
        try {
            if (closed.get() || request.responseCode != 206 ||
                request.getHeaderField("ETag") != etag ||
                request.getHeaderField("Content-Range") != "bytes $start-$end/$size" ||
                !identityEncoding(request)
            ) throw IOException("Media changed or range refused")
            request.inputStream.use { input ->
                var left = end - start + 1
                val buffer = ByteArray(32 * 1024)
                while (left > 0) {
                    if (closed.get()) throw IOException("Scan closed")
                    val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    if (count <= 0) throw IOException("Truncated media range")
                    output.write(buffer, 0, count)
                    left -= count
                }
            }
        } finally {
            connection.compareAndSet(request, null)
            request.disconnect()
        }
    }

    override fun close() {
        closed.set(true)
        connection.getAndSet(null)?.disconnect()
    }

    companion object {
        private val totalPattern = Regex("bytes 0-0/(\\d+)")
        private val extensions = setOf("mkv", "mp4", "webm", "mov", "m4v", "avi", "ts", "mpg", "mpeg", "flv", "ogv", "wav", "mp3", "m4a", "flac")

        fun open(
            url: String,
            headers: Map<String, String>,
            allowedHost: (URI) -> Boolean = ::publicMediaHost,
        ): DirectFingerprintRangeSource? {
            val uri = try { URI(url) } catch (_: Exception) { return null }
            if (uri.scheme !in setOf("http", "https") || uri.userInfo != null || uri.fragment != null ||
                uri.path.orEmpty().substringAfterLast('.', "").lowercase() !in extensions || !allowedHost(uri)
            ) return null
            val request = try { connect(uri, headers, 0, 0, null) } catch (_: IOException) { return null }
            return try {
                if (request.responseCode != 206 || !identityEncoding(request)) return null
                val tag = request.getHeaderField("ETag") ?: return null
                if (!tag.startsWith('"') || !tag.endsWith('"') || tag.length > 512) return null
                val type = request.contentType.orEmpty().substringBefore(';').lowercase()
                if (!(type.startsWith("video/") || type.startsWith("audio/") ||
                        type == "application/octet-stream")) return null
                val total = totalPattern.matchEntire(request.getHeaderField("Content-Range").orEmpty())
                    ?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it in 1..(1L shl 45) } ?: return null
                DirectFingerprintRangeSource(uri, headers.toMap(), tag, total)
            } catch (_: IOException) {
                null
            } finally {
                request.disconnect()
            }
        }

        private fun identityEncoding(request: HttpURLConnection): Boolean =
            request.contentEncoding.let { it == null || it.equals("identity", true) }

        private fun connect(uri: URI, headers: Map<String, String>, start: Long, end: Long, etag: String?): HttpURLConnection =
            (uri.toURL().openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 2_500
                readTimeout = 2_500
                for ((name, value) in headers) {
                    if (name.lowercase() !in setOf("range", "if-match", "if-range", "accept-encoding", "host", "connection")) {
                        setRequestProperty(name, value)
                    }
                }
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("Range", "bytes=$start-$end")
                if (etag != null) setRequestProperty("If-Match", etag)
            }

        private fun publicMediaHost(uri: URI): Boolean {
            val host = uri.host ?: return false
            return try {
                val addresses = InetAddress.getAllByName(host)
                addresses.isNotEmpty() && addresses.all {
                    !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress &&
                        !it.isSiteLocalAddress && !it.isMulticastAddress &&
                        !(it.address.size == 16 && (it.address[0].toInt() and 0xfe) == 0xfc)
                }
            } catch (_: IOException) {
                false
            }
        }
    }
}
