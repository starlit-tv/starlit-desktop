package com.nuvio.app.features.player.skip

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class FingerprintRangeSourceTest {
    @Test
    fun rangesAreBoundedAndMalformedRangesAreRejected() {
        assertEquals(2L..5L, FingerprintRangeRelay.parseRange("bytes=2-5", 10))
        assertEquals(2L..9L, FingerprintRangeRelay.parseRange("bytes=2-", 10))
        assertNull(FingerprintRangeRelay.parseRange("bytes=2-99999999999999999999999", 10))
        assertNull(FingerprintRangeRelay.parseRange("bytes=0-1,4-5", 10))
        assertNull(FingerprintRangeRelay.parseRange("bytes=10-", 10))
    }

    @Test
    fun relayRequiresTokenAndEnforcesByteBudget() {
        val data = ByteArray(100) { it.toByte() }
        val source = object : FingerprintRangeSource {
            override val size = data.size.toLong()
            override val identity = "fixture"
            override val permitsAutomatic = false
            override fun availableEnd(start: Long, end: Long) = end
            override fun copy(start: Long, end: Long, output: OutputStream) =
                output.write(data, start.toInt(), (end - start + 1).toInt())
            override fun close() = Unit
        }
        FingerprintRangeRelay(source, 12).use { relay ->
            val unauthorized = connection(relay.url.substringBeforeLast('/') + "/wrong")
            try { assertEquals(404, unauthorized.responseCode) } finally { unauthorized.disconnect() }
            val first = connection(relay.url, "bytes=3-9")
            try {
                assertEquals(206, first.responseCode)
                assertContentEquals(data.copyOfRange(3, 10), first.inputStream.use { it.readBytes() })
            } finally { first.disconnect() }
            val second = connection(relay.url, "bytes=20-")
            try {
                assertEquals("bytes 20-24/100", second.getHeaderField("Content-Range"))
                assertContentEquals(data.copyOfRange(20, 25), second.inputStream.use { it.readBytes() })
            } finally { second.disconnect() }
            val exhausted = connection(relay.url, "bytes=0-1")
            try { assertEquals(503, exhausted.responseCode) } finally { exhausted.disconnect() }
        }
    }

    @Test
    fun directReadRequiresStableEditionAndDoesNotFollowRedirects() {
        val data = ByteArray(40) { it.toByte() }
        var changed = false
        var redirected = false
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/media.mp4") { exchange ->
            try {
                val range = assertNotNull(FingerprintRangeRelay.parseRange(exchange.requestHeaders.getFirst("Range"), data.size.toLong()))
                val tag = if (changed) "\"edition-b\"" else "\"edition-a\""
                exchange.responseHeaders.set("ETag", tag)
                exchange.responseHeaders.set("Content-Type", "video/mp4")
                exchange.responseHeaders.set("Content-Range", "bytes ${range.first}-${range.last}/${data.size}")
                exchange.sendResponseHeaders(206, range.last - range.first + 1)
                exchange.responseBody.write(data, range.first.toInt(), (range.last - range.first + 1).toInt())
            } finally { exchange.close() }
        }
        server.createContext("/redirect.mp4") { exchange ->
            exchange.responseHeaders.set("Location", "/target.mp4")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/target.mp4") { exchange ->
            redirected = true
            exchange.sendResponseHeaders(500, -1)
            exchange.close()
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            assertNull(DirectFingerprintRangeSource.open("$base/media.mp4", emptyMap()))
            assertNull(DirectFingerprintRangeSource.open("$base/redirect.mp4", emptyMap()) { true })
            assertTrue(!redirected)
            val source = assertNotNull(DirectFingerprintRangeSource.open("$base/media.mp4", emptyMap()) { true })
            source.use {
                val output = ByteArrayOutputStream()
                source.copy(5, 12, output)
                assertContentEquals(data.copyOfRange(5, 13), output.toByteArray())
                changed = true
                assertFailsWith<java.io.IOException> { source.copy(5, 12, ByteArrayOutputStream()) }
            }
        } finally { server.stop(0) }
    }

    @Test
    fun torrentFileReadsOnlyCompleteExistingPiecesWithCorrectFileOffset() {
        val dir = Files.createTempDirectory("starlit-fingerprint-cache-test")
        val hash = "a".repeat(40)
        var active = true
        val snapshot = Json.parseToJsonElement("""
            {"Hash":"$hash","PiecesLength":16384,"PiecesCount":3,
             "Torrent":{"torrent_size":40000,"file_stats":[{"id":1,"length":1000},{"id":2,"length":39000}]},
             "Pieces":{"0":{"Completed":true,"Size":16384,"Length":16384},
                       "1":{"Completed":true,"Size":16384,"Length":16384},
                       "2":{"Completed":false,"Size":7232,"Length":16384}}}
        """.trimIndent()).jsonObject
        val piece0 = ByteArray(16384) { 11 }
        val piece1 = ByteArray(16384) { 22 }
        Files.write(dir.resolve("0"), piece0)
        Files.write(dir.resolve("1"), piece1)
        try {
            val source = assertNotNull(CachedTorrentFingerprintSource.fromSnapshot(snapshot, hash, 2, dir) { active })
            assertEquals(31_767L, source.availableEnd(0, 38_999))
            assertNull(source.availableEnd(31_768, 38_999))
            val output = ByteArrayOutputStream()
            source.copy(15_380, 15_390, output)
            assertContentEquals(ByteArray(11) { if (it < 4) 11 else 22 }, output.toByteArray())
            // The final piece is physically shorter, but TorrServer's /cache
            // Length field always carries the nominal piece length.
            Files.write(dir.resolve("2"), ByteArray(7232) { 33 })
            assertNull(source.availableEnd(31_768, 38_999))
            val complete = Json.parseToJsonElement(snapshot.toString().replace(
                "\"Completed\":false", "\"Completed\":true",
            )).jsonObject
            val completed = assertNotNull(CachedTorrentFingerprintSource.fromSnapshot(complete, hash, 2, dir) { active })
            assertEquals(38_999L, completed.availableEnd(31_768, 38_999))
            val tail = ByteArrayOutputStream()
            completed.copy(38_990, 38_999, tail)
            assertContentEquals(ByteArray(10) { 33 }, tail.toByteArray())
            Files.delete(dir.resolve("1"))
            assertNull(source.availableEnd(15_384, 15_400))
            active = false
            assertNull(source.availableEnd(0, 100))
        } finally {
            Files.deleteIfExists(dir.resolve("0"))
            Files.deleteIfExists(dir.resolve("1"))
            Files.deleteIfExists(dir.resolve("2"))
            Files.deleteIfExists(dir)
        }
    }

    private fun connection(url: String, range: String? = null): HttpURLConnection =
        (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 2_000
            readTimeout = 2_000
            range?.let { setRequestProperty("Range", it) }
        }
}
