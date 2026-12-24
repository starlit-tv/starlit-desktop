package com.nuvio.app.features.p2p

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TorrentSwarmCacheTest {
    private val root: Path = Files.createTempDirectory("swarm-cache")
    private val config: File = root.resolve("config").toFile()
    private val state: Path = config.toPath().resolve("nuvio-engine-state")
    private var clock = System.currentTimeMillis()
    private val cache = TorrentSwarmCache(root.resolve("swarm")) { clock }

    @AfterTest fun cleanUp() { root.toFile().deleteRecursively() }

    @Test fun metadataAndConnectedPeersSurviveTheEngineSession() {
        val info = info("movie.mkv")
        val hash = saveResume(info, peers = "\u007f\u0000\u0000\u0001\u001a\u00e1".latin1())
        assertTrue(cache.remember(hash, config))
        config.deleteRecursively()

        val known = assertNotNull(cache.torrent(hash))
        assertContentEquals(info, known.info)
        assertEquals(listOf("127.0.0.1:6881"), known.peers)
        val torrent = assertNotNull(BencodeDictionary.parse(known.torrentFile(listOf("udp://a:1", "http://b/x"))))
        assertContentEquals(info, torrent.raw("info"))
        assertEquals("9:udp://a:1", torrent.raw("announce")?.decodeToString())
        assertEquals("ll9:udp://a:1el10:http://b/xee", torrent.raw("announce-list")?.decodeToString())
        assertNull(assertNotNull(BencodeDictionary.parse(known.torrentFile(emptyList()))).raw("announce"))
    }

    @Test fun stalePeersAreIgnoredButVerifiedMetadataIsKept() {
        val hash = saveResume(info("movie.mkv"), peers = ByteArray(6) { 9 })
        cache.remember(hash, config)
        clock += 25L * 60 * 60 * 1000
        assertEquals(emptyList(), assertNotNull(cache.torrent(hash)).peers)
    }

    @Test fun damagedMetadataIsDiscardedInsteadOfReachingTheEngine() {
        val hash = saveResume(info("movie.mkv"))
        cache.remember(hash, config)
        val file = root.resolve("swarm/torrents/$hash")
        val bytes = Files.readAllBytes(file)
        bytes[bytes.indexOf('m'.code.toByte())] = 'x'.code.toByte()
        Files.write(file, bytes)
        assertNull(cache.torrent(hash))
        assertFalse(Files.exists(file))
    }

    @Test fun onlyMatchingPublicV1MetadataIsStored() {
        val cases = listOf(info("a", "7:privatei1e"), info("a", "").let {
            "d6:lengthi1e12:meta versioni2e4:name1:a12:piece lengthi16384e6:pieces0:e".latin1()
        })
        for (info in cases) {
            val hash = saveResume(info)
            // The state was readable, so running playback must not keep examining it.
            assertTrue(cache.remember(hash, config))
            assertNull(cache.torrent(hash))
        }
        val other = "f".repeat(40)
        resume(other).also { Files.createDirectories(it.parent) }.let { Files.write(it, resumeData(info("a"), ByteArray(0))) }
        assertTrue(cache.remember(other, config))
        assertNull(cache.torrent(other))
        assertFalse(cache.remember("e".repeat(40), config))
    }

    @Test fun unreadableInputNeverBecomesAnEntry() {
        val hash = "a".repeat(40)
        Files.createDirectories(resume(hash).parent)
        for (input in listOf("", "d", "d4:infod", "d4:info9999999999:x", "d4:infoi1", "le", "d1:a" + "l".repeat(10_000), "de trailing")) {
            Files.write(resume(hash), input.latin1())
            cache.remember(hash, config)
            assertNull(cache.torrent(hash), input.take(30))
        }
        assertNull(cache.torrent("../../escape"))
        assertTrue(cache.remember("../../escape", config))
    }

    @Test fun nextSessionStartsFromKnownNodesWithoutTheOldIdentity() {
        val nodes = "5:nodesl" + "6:abcdef".repeat(8) + "e"
        saveSession("d9:dht stated7:node-idl24:${"i".repeat(24)}e${nodes}ee")
        cache.rememberNodes(config)
        config.deleteRecursively()
        cache.restoreNodes(config)
        assertEquals("d9:dht stated${nodes}ee", Files.readString(state.resolve("session.dht")))

        // An offline session must not wipe what an earlier one learned.
        saveSession("d9:dht stated5:nodesl6:abcdefeee")
        cache.rememberNodes(config)
        cache.restoreNodes(config)
        assertEquals("d9:dht stated5:nodesl6:abcdefeee", Files.readString(state.resolve("session.dht")), "live state wins")
        config.deleteRecursively()
        cache.restoreNodes(config)
        assertEquals("d9:dht stated${nodes}ee", Files.readString(state.resolve("session.dht")))

        config.deleteRecursively()
        clock += 4L * 24 * 60 * 60 * 1000
        cache.restoreNodes(config)
        assertFalse(Files.exists(state.resolve("session.dht")))
    }

    @Test fun oldestEntriesMakeRoomAndClearRemovesEverything() {
        val hashes = (0 until 514).map { index ->
            val hash = saveResume(info("file-$index"))
            cache.remember(hash, config)
            // Distinct ages do not depend on the file system's timestamp resolution.
            val file = root.resolve("swarm/torrents/$hash")
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(clock - (514 - index) * 1_000L))
            hash
        }
        assertNull(cache.torrent(hashes[0]))
        assertNotNull(cache.torrent(hashes[513]))
        assertTrue(cache.clear() > 0)
        assertNull(cache.torrent(hashes[513]))
        assertEquals(0, cache.clear())
    }

    private fun info(name: String, extra: String = ""): ByteArray =
        "d6:lengthi1e4:name${name.length}:${name}12:piece lengthi16384e6:pieces20:${"p".repeat(20)}${extra}e".latin1()

    private fun saveResume(info: ByteArray, peers: ByteArray = ByteArray(0)): String {
        val hash = MessageDigest.getInstance("SHA-1").digest(info).joinToString("") { "%02x".format(it) }
        Files.createDirectories(resume(hash).parent)
        Files.write(resume(hash), resumeData(info, peers))
        return hash
    }

    private fun resumeData(info: ByteArray, peers: ByteArray): ByteArray =
        "d11:active_timei3e4:info".latin1() + info + "5:peers${peers.size}:".latin1() + peers + "e".latin1()

    private fun saveSession(contents: String) {
        Files.createDirectories(state)
        Files.writeString(state.resolve("session.dht"), contents)
    }

    private fun resume(hash: String): Path = state.resolve("resume/$hash.pieces.resume")
    private fun String.latin1(): ByteArray = toByteArray(Charsets.ISO_8859_1)
}
