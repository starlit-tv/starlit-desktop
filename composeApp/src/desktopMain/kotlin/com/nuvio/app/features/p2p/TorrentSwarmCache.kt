package com.nuvio.app.features.p2p

import co.touchlab.kermit.Logger
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Metadata that has already been matched to its infohash, plus the peers which recently served it. */
internal class CachedTorrent(val info: ByteArray, val peers: List<String>) {
    /** Trackers stay in magnet order, one per tier, exactly as the engine reads them from a magnet. */
    fun torrentFile(trackers: List<String>): ByteArray {
        val announce = if (trackers.isEmpty()) ByteArray(0) else {
            val tiers = trackers.fold(ByteArray(0)) { list, url -> list + "l".toByteArray() + bencoded(url) + "e".toByteArray() }
            "8:announce".toByteArray() + bencoded(trackers.first()) +
                "13:announce-listl".toByteArray() + tiers + "e".toByteArray()
        }
        return "d".toByteArray() + announce + "4:info".toByteArray() + info + "e".toByteArray()
    }
}

/**
 * Remembers what the native engine learned about a swarm after its session directory is retired.
 * Without it, replaying or downloading a torrent repeats the whole peer and metadata search, and
 * every engine start rebuilds the DHT routing table from the public bootstrap routers.
 *
 * It only reads the engine's own state files. Anything missing, damaged or in an unknown layout
 * counts as "not cached", and the ordinary magnet lookup runs instead.
 */
internal class TorrentSwarmCache(
    private val root: Path,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val log = Logger.withTag("TorrentSwarmCache")
    private val torrents = root.resolve("torrents")
    private val nodes = root.resolve("dht-nodes")

    fun torrent(hash: String): CachedTorrent? = quietly("read torrent metadata") {
        val file = entry(hash) ?: return@quietly null
        val saved = readBounded(file) ?: return@quietly null
        val state = BencodeDictionary.parse(saved)
        val info = state?.raw("info")
        if (info == null || sha1(info) != hash) {
            Files.deleteIfExists(file)
            return@quietly null
        }
        val age = now() - Files.getLastModifiedTime(file).toMillis()
        CachedTorrent(info, if (age <= PEER_LIFETIME_MS) endpoints(state) else emptyList())
    }

    /** Returns true once the engine has saved state for [hash], even if that state is not cacheable. */
    fun remember(hash: String, configurationDirectory: File): Boolean = quietly("save torrent metadata") {
        val file = entry(hash) ?: return@quietly true
        val resume = RESUME_SUFFIXES.firstNotNullOfOrNull { suffix ->
            readBounded(engineState(configurationDirectory).resolve("resume").resolve(hash + suffix))
        } ?: return@quietly false
        val state = BencodeDictionary.parse(resume) ?: return@quietly true
        val info = state.raw("info")?.takeIf { it.size <= MAX_INFO_BYTES && sha1(it) == hash } ?: return@quietly true
        val description = BencodeDictionary.parse(info) ?: return@quietly true
        // A private torrent disables DHT as soon as its metadata is known, so its first lookup must
        // stay unchanged. v2 metadata also needs piece layers, which are not part of the info dictionary.
        if (description.raw("private")?.contentEquals("i1e".toByteArray()) == true ||
            description.raw("meta version") != null) return@quietly true
        val peers = state.compactPeers("peers", IPV4_BYTES)
        val peers6 = state.compactPeers("peers6", IPV6_BYTES)
        write(file, "d4:info".toByteArray() + info + "5:peers".toByteArray() + bencoded(peers) +
            "6:peers6".toByteArray() + bencoded(peers6) + "e".toByteArray())
        trim()
        true
    } ?: true

    /** Seeds a new engine session. The per-session DHT identity is never carried over. */
    fun restoreNodes(configurationDirectory: File) {
        quietly("restore DHT nodes") {
            val destination = engineState(configurationDirectory).resolve("session.dht")
            if (Files.exists(destination, NOFOLLOW_LINKS)) return@quietly
            val saved = readBounded(nodes) ?: return@quietly
            if (now() - Files.getLastModifiedTime(nodes).toMillis() > NODE_LIFETIME_MS) return@quietly
            if (BencodeDictionary.parse(saved)?.dictionary("dht state") == null) return@quietly
            write(destination, saved)
        }
    }

    fun rememberNodes(configurationDirectory: File) {
        quietly("save DHT nodes") {
            val saved = readBounded(engineState(configurationDirectory).resolve("session.dht")) ?: return@quietly
            val state = BencodeDictionary.parse(saved)?.dictionary("dht state") ?: return@quietly
            val known = listOf("nodes", "nodes6").mapNotNull { key -> state.raw(key)?.let { key to it } }
            // An offline or blocked session must not replace a useful table with an empty one.
            if (known.sumOf { (key, _) -> state.listSize(key) } < MIN_NODES) return@quietly
            write(nodes, known.fold("d9:dht stated".toByteArray()) { all, (key, value) -> all + bencoded(key) + value } +
                "ee".toByteArray())
        }
    }

    fun clear(): Long = quietly("clear torrent metadata") {
        (entries() + nodes).sumOf { file ->
            val bytes = if (Files.isRegularFile(file, NOFOLLOW_LINKS)) Files.size(file) else 0L
            if (Files.deleteIfExists(file)) bytes else 0L
        }
    } ?: 0L

    private fun trim() {
        val newestFirst = entries().map { Triple(it, Files.getLastModifiedTime(it).toMillis(), Files.size(it)) }
            .sortedByDescending { it.second }
        var bytes = 0L
        newestFirst.forEachIndexed { index, (file, _, size) ->
            bytes += size
            if (index >= MAX_ENTRIES || bytes > MAX_TOTAL_BYTES) Files.deleteIfExists(file)
        }
    }

    private fun entries(): List<Path> = if (!Files.isDirectory(torrents, NOFOLLOW_LINKS)) emptyList() else
        Files.newDirectoryStream(torrents).use { files ->
            files.filter { INFO_HASH.matches(it.fileName.toString()) && Files.isRegularFile(it, NOFOLLOW_LINKS) }
        }

    private fun entry(hash: String): Path? = hash.takeIf(INFO_HASH::matches)?.let(torrents::resolve)

    private fun readBounded(file: Path): ByteArray? =
        if (Files.isRegularFile(file, NOFOLLOW_LINKS) && Files.size(file) in 1..MAX_STATE_BYTES) Files.readAllBytes(file)
        else null

    private fun write(destination: Path, contents: ByteArray) {
        Files.createDirectories(destination.parent)
        val temporary = Files.createTempFile(destination.parent, "swarm-", ".tmp")
        try {
            Files.write(temporary, contents)
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temporary) }
    }

    // Callers are stopping or starting an engine; no cache problem may interrupt that.
    private fun <T> quietly(operation: String, action: () -> T): T? = try {
        action()
    } catch (e: Exception) {
        log.w(e) { "Could not $operation" }
        null
    }

    private companion object {
        val INFO_HASH = Regex("[0-9a-f]{40}")
        // Written by the pinned engine; StarlitEngineBackendTest fails if an update moves them.
        val RESUME_SUFFIXES = listOf(".pieces.resume", ".resume")
        // The engine accepts at most 4 MiB of torrent data, including the trackers added on load.
        const val MAX_INFO_BYTES = 4 * 1024 * 1024 - 64 * 1024
        const val MAX_STATE_BYTES = 16L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
        const val MAX_ENTRIES = 512
        const val MIN_NODES = 8
        const val PEER_LIFETIME_MS = 24L * 60 * 60 * 1000
        // Mostly dead nodes are slower to try than asking the bootstrap routers.
        const val NODE_LIFETIME_MS = 3 * PEER_LIFETIME_MS

        fun engineState(configurationDirectory: File): Path =
            configurationDirectory.toPath().resolve("nuvio-engine-state")
    }
}

private const val IPV4_BYTES = 6
private const val IPV6_BYTES = 18
private const val MAX_PEERS = 32

private fun bencoded(value: String): ByteArray = bencoded(value.toByteArray())
private fun bencoded(value: ByteArray): ByteArray = "${value.size}:".toByteArray() + value

private fun sha1(data: ByteArray): String =
    MessageDigest.getInstance("SHA-1").digest(data).joinToString("") { "%02x".format(it) }

/** The engine lists peers it was connected to first, so a prefix keeps the useful ones. */
private fun BencodeDictionary.compactPeers(key: String, width: Int): ByteArray =
    text(key)?.let { it.copyOf(minOf(it.size / width, MAX_PEERS) * width) } ?: ByteArray(0)

private fun endpoints(state: BencodeDictionary): List<String> = buildList {
    for ((key, width) in listOf("peers" to IPV4_BYTES, "peers6" to IPV6_BYTES)) {
        val peers = state.compactPeers(key, width)
        for (start in peers.indices step width) {
            val portOffset = start + width - 2
            val port = (peers[portOffset].toInt() and 0xff shl 8) or (peers[portOffset + 1].toInt() and 0xff)
            val address = InetAddress.getByAddress(peers.copyOfRange(start, portOffset)).hostAddress
            if (port != 0) add(if (':' in address) "[$address]:$port" else "$address:$port")
        }
    }
}.take(MAX_PEERS)

/** Locates raw values without re-encoding them, which would change an infohash. */
internal class BencodeDictionary private constructor(
    private val data: ByteArray,
    private val values: Map<String, IntRange>,
) {
    fun raw(key: String): ByteArray? = values[key]?.let(data::sliceArray)

    fun text(key: String): ByteArray? = values[key]?.let { range ->
        if (data[range.first] in DIGITS) data.sliceArray(Scanner(data).text(range.first)) else null
    }

    fun dictionary(key: String): BencodeDictionary? = raw(key)?.let(::parse)

    fun listSize(key: String): Int {
        val range = values[key] ?: return 0
        if (data[range.first] != 'l'.code.toByte()) return 0
        val scanner = Scanner(data)
        var position = range.first + 1
        var size = 0
        while (position < range.last) {
            position = scanner.end(position)
            size += 1
        }
        return size
    }

    private class Scanner(private val data: ByteArray) {
        /** Index just past the value starting at [start]. */
        fun end(start: Int, depth: Int = 0): Int {
            require(depth <= MAX_DEPTH) { "Nested too deeply" }
            return when (byte(start)) {
                'i'.code.toByte() -> {
                    var position = start + 1
                    while (byte(position) != END) position += 1
                    position + 1
                }
                'l'.code.toByte() -> {
                    var position = start + 1
                    while (byte(position) != END) position = end(position, depth + 1)
                    position + 1
                }
                'd'.code.toByte() -> {
                    var position = start + 1
                    while (byte(position) != END) position = end(text(position).last + 1, depth + 1)
                    position + 1
                }
                else -> text(start).last + 1
            }
        }

        /** Payload range of the length-prefixed string starting at [start]. */
        fun text(start: Int): IntRange {
            var position = start
            var length = 0L
            while (byte(position) in DIGITS) {
                length = length * 10 + (byte(position) - '0'.code.toByte())
                require(length <= data.size) { "Truncated string" }
                position += 1
            }
            require(position > start && byte(position) == ':'.code.toByte()) { "Invalid string" }
            val first = position + 1
            require(first + length <= data.size) { "Truncated string" }
            return first until first + length.toInt()
        }

        fun byte(index: Int): Byte {
            require(index in data.indices) { "Truncated value" }
            return data[index]
        }
    }

    companion object {
        private const val MAX_DEPTH = 64
        private val END = 'e'.code.toByte()
        private val DIGITS = '0'.code.toByte()..'9'.code.toByte()

        fun parse(data: ByteArray): BencodeDictionary? = try {
            val scanner = Scanner(data)
            require(scanner.byte(0) == 'd'.code.toByte()) { "Not a dictionary" }
            val values = mutableMapOf<String, IntRange>()
            var position = 1
            while (scanner.byte(position) != END) {
                val key = scanner.text(position)
                val end = scanner.end(key.last + 1)
                values[String(data, key.first, key.last + 1 - key.first, Charsets.ISO_8859_1)] = key.last + 1 until end
                position = end
            }
            require(position == data.lastIndex) { "Trailing data" }
            BencodeDictionary(data, values)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
