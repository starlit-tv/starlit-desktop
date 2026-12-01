package com.nuvio.app.features.player.skip

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal interface FingerprintRangeSource : Closeable {
    val size: Long
    val identity: String
    val permitsAutomatic: Boolean
    fun availableEnd(start: Long, end: Long): Long?
    fun copy(start: Long, end: Long, output: OutputStream)
}

/** A private one-resource relay, not a general-purpose proxy or media download. */
internal class FingerprintRangeRelay(
    private val source: FingerprintRangeSource,
    private var remainingBytes: Long = MAX_SCAN_BYTES,
) : Closeable {
    private val active = AtomicBoolean(true)
    private var requests = 0
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "starlit-fingerprint-relay").apply { isDaemon = true }
    }
    private val token = Base64.getUrlEncoder().withoutPadding().encodeToString(
        ByteArray(24).also { SecureRandom().nextBytes(it) },
    )
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = this@FingerprintRangeRelay.executor
        createContext("/") { exchange -> handle(exchange) }
        start()
    }
    val url: String get() = "http://127.0.0.1:${server.address.port}/$token"
    val identity: String get() = source.identity
    val permitsAutomatic: Boolean get() = source.permitsAutomatic

    private fun handle(exchange: HttpExchange) {
        try {
            if (!active.get() || exchange.requestURI.rawPath != "/$token" ||
                exchange.requestURI.rawQuery != null || exchange.requestMethod !in setOf("GET", "HEAD")
            ) {
                exchange.sendResponseHeaders(404, -1)
                return
            }
            exchange.responseHeaders.set("Accept-Ranges", "bytes")
            exchange.responseHeaders.set("Content-Type", "application/octet-stream")
            if (exchange.requestMethod == "HEAD") {
                exchange.responseHeaders.set("Content-Length", source.size.toString())
                exchange.sendResponseHeaders(200, -1)
                return
            }
            val range = parseRange(exchange.requestHeaders.getFirst("Range"), source.size) ?: run {
                exchange.sendResponseHeaders(416, -1)
                return
            }
            if (remainingBytes <= 0 || ++requests > MAX_REQUESTS) {
                exchange.sendResponseHeaders(503, -1)
                return
            }
            val start = range.first
            val limit = start + minOf(range.last - start, remainingBytes - 1)
            val end = source.availableEnd(start, limit) ?: run {
                exchange.sendResponseHeaders(416, -1)
                return
            }
            val length = end - start + 1
            if (length <= 0 || end > limit) {
                exchange.sendResponseHeaders(416, -1)
                return
            }
            exchange.responseHeaders.set("Content-Range", "bytes $start-$end/${source.size}")
            exchange.sendResponseHeaders(206, length)
            source.copy(start, end, object : OutputStream() {
                override fun write(value: Int) {
                    remainingBytes--
                    exchange.responseBody.write(value)
                }
                override fun write(bytes: ByteArray, offset: Int, count: Int) {
                    remainingBytes -= count
                    exchange.responseBody.write(bytes, offset, count)
                }
            })
        } catch (_: IOException) {
            // Evicted cache pieces, cancelled scans and failed ranges are normal.
        } catch (_: IllegalArgumentException) {
        } finally {
            exchange.close()
        }
    }

    override fun close() {
        if (!active.compareAndSet(true, false)) return
        try {
            source.close()
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    companion object {
        const val MAX_SCAN_BYTES = 96L * 1024 * 1024
        private const val MAX_REQUESTS = 24
        private val rangePattern = Regex("bytes=(\\d+)-(\\d*)")

        internal fun parseRange(value: String?, size: Long): LongRange? {
            if (size <= 0) return null
            if (value == null) return 0L until size
            val match = rangePattern.matchEntire(value) ?: return null
            val start = match.groupValues[1].toLongOrNull() ?: return null
            val endText = match.groupValues[2]
            val end = if (endText.isEmpty()) size - 1 else endText.toLongOrNull() ?: return null
            if (start !in 0 until size || end < start) return null
            return start..minOf(end, size - 1)
        }
    }
}
