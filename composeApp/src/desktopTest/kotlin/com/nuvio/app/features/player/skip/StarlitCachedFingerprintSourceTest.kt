package com.nuvio.app.features.player.skip

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class StarlitCachedFingerprintSourceTest {
    @Test fun cacheOnlySourceBoundsRangesAndRejectsRetiredPlayback() {
        val bytes = byteArrayOf(2, 3, 4)
        val requests = AtomicInteger()
        val active = AtomicBoolean(true)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val path = "/stream/" + "a".repeat(64)
        server.createContext("$path/cache") { exchange ->
            requests.incrementAndGet()
            assertEquals("GET", exchange.requestMethod)
            assertEquals("bytes=2-1048577", exchange.requestHeaders.getFirst("Range"))
            exchange.responseHeaders.set("Content-Range", "bytes 2-4/2000000")
            exchange.sendResponseHeaders(206, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            StarlitCachedFingerprintSource(URI("http://127.0.0.1:${server.address.port}$path"),
                2_000_000L, "fixture", active::get).use { source ->
                assertEquals(4L, source.availableEnd(2L, 1_999_999L))
                val output = ByteArrayOutputStream()
                source.copy(2, 4, output)
                assertContentEquals(bytes, output.toByteArray())
                assertFailsWith<IOException> { source.copy(2, 4, output) }
                active.set(false)
                assertNull(source.availableEnd(2, 4))
                assertEquals(1, requests.get())
            }
        } finally { server.stop(0) }
    }

    @Test fun mismatchedContentRangeIsNeverCopied() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/stream/" + "b".repeat(64) + "/cache") { exchange ->
            exchange.responseHeaders.set("Content-Range", "bytes 1-3/10")
            exchange.sendResponseHeaders(206, 3)
            exchange.responseBody.use { it.write(byteArrayOf(1, 2, 3)) }
        }
        server.start()
        try {
            StarlitCachedFingerprintSource(URI("http://127.0.0.1:${server.address.port}/stream/" + "b".repeat(64)),
                10, "fixture") { true }.use { source ->
                assertNull(source.availableEnd(0, 3))
                assertFailsWith<IOException> { source.copy(0, 3, ByteArrayOutputStream()) }
            }
        } finally { server.stop(0) }
    }
}
