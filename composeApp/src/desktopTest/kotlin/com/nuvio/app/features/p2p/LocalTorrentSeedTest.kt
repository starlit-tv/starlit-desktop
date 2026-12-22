package com.nuvio.app.features.p2p

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalTorrentSeedTest {
    @Test fun trackerResponseAdvertisesALoopbackPlaintextPeer() {
        val payload = ByteArray(16384) { (it % 251).toByte() }
        LocalTorrentSeed(payload).use { seed ->
            val response = announceBytes(seed, 0, "started")
            val marker = "5:peers6:".toByteArray()
            val start = (0..(response.size - marker.size - 6))
                .firstOrNull { offset -> marker.indices.all { response[offset + it] == marker[it] } }
                ?: error("Announce response missing compact peer list")
            val peer = response.copyOfRange(start + marker.size, start + marker.size + 6)
            assertContentEquals(byteArrayOf(127, 0, 0, 1), peer.copyOfRange(0, 4))
            val seedPort = ((peer[4].toInt() and 0xff) shl 8) or (peer[5].toInt() and 0xff)
            assertTrue(seedPort in 1..65535)

            // Non-plaintext (MSE-like) probes must be rejected cleanly without failing the seed.
            // Closing a socket with unread bytes may deliver EOF or TCP RST depending on the OS stack.
            Socket("127.0.0.1", seedPort).use { probe ->
                probe.soTimeout = 3_000
                probe.getOutputStream().write(ByteArray(68) { 0x42 })
                probe.getOutputStream().flush()
                val rejected = try {
                    probe.getInputStream().read() == -1
                } catch (_: SocketException) {
                    true
                }
                assertTrue(rejected)
            }
            assertNull(seed.failure.get())

            Socket("127.0.0.1", seedPort).use { socket ->
                socket.soTimeout = 5_000
                val input = DataInputStream(socket.getInputStream())
                val output = DataOutputStream(socket.getOutputStream())
                output.writeByte(19)
                output.writeBytes("BitTorrent protocol")
                output.write(ByteArray(8))
                output.write(seed.infoHash)
                output.writeBytes("-FIXTEST-01234567890")
                output.flush()
                val handshake = ByteArray(68).also(input::readFully)
                assertEquals(19, handshake[0].toInt())
                assertContentEquals(seed.infoHash, handshake.copyOfRange(28, 48))
                assertEquals(2, input.readInt())
                assertEquals(5, input.readUnsignedByte())
                assertEquals(128, input.readUnsignedByte())
                assertEquals(1, input.readInt())
                assertEquals(1, input.readUnsignedByte())
                output.writeInt(13)
                output.writeByte(6)
                output.writeInt(0)
                output.writeInt(0)
                output.writeInt(payload.size)
                output.flush()
                assertEquals(9 + payload.size, input.readInt())
                assertEquals(7, input.readUnsignedByte())
                assertEquals(0, input.readInt())
                assertEquals(0, input.readInt())
                assertContentEquals(payload, ByteArray(payload.size).also(input::readFully))
            }
        }
    }

    @Test fun invalidAndStoppedAnnouncesDoNotConsumeTheSeed() {
        val payload = ByteArray(16384) { (it % 251).toByte() }
        LocalTorrentSeed(payload).use { seed ->
            ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { stopped ->
                announce(seed, 0, "started")
                announce(seed, stopped.localPort, "stopped")
                stopped.soTimeout = 300
                assertFailsWith<SocketTimeoutException> { stopped.accept().close() }
            }
            ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { listener ->
                listener.soTimeout = 5000
                announce(seed, listener.localPort, "started")
                verifyPiece(listener, payload)
            }
        }
    }

    @Test fun failedFirstPortDoesNotPreventAReachableListener() {
        val payload = ByteArray(16384) { (it % 251).toByte() }
        LocalTorrentSeed(payload).use { seed ->
            // Bind the live listener before releasing the dead port so the OS
            // cannot accidentally allocate the same port for both endpoints.
            ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { listener ->
                val deadPort = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { it.localPort }
                announce(seed, deadPort, "started")
                listener.soTimeout = 5000
                announce(seed, listener.localPort, "started")
                verifyPiece(listener, payload)
            }
        }
    }

    @Test fun failedHandshakeIsRetriedWithoutAnotherAnnounce() {
        val payload = ByteArray(16384) { (it % 251).toByte() }
        LocalTorrentSeed(payload).use { seed ->
            ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { listener ->
                listener.soTimeout = 5000
                announce(seed, listener.localPort, "started")
                listener.accept().close()
                verifyPiece(listener, payload)
            }
        }
    }

    private fun announce(seed: LocalTorrentSeed, port: Int, event: String) {
        announceBytes(seed, port, event)
    }

    private fun announceBytes(seed: LocalTorrentSeed, port: Int, event: String): ByteArray {
        val url = seed.torrentUrl.substringBeforeLast('/') + "/announce?port=$port&event=$event"
        return URI(url).toURL().openStream().use { it.readBytes() }
    }

    private fun verifyPiece(listener: ServerSocket, payload: ByteArray) = listener.accept().use { socket ->
        socket.soTimeout = 5000
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        val handshake = ByteArray(68).also(input::readFully)
        assertEquals(19, handshake[0].toInt())
        output.write(handshake.copyOf().apply {
            "-FIXTEST-01234567890".toByteArray().copyInto(this, 48)
        })
        output.flush()
        assertEquals(2, input.readInt())
        assertEquals(5, input.readUnsignedByte())
        assertEquals(128, input.readUnsignedByte())
        assertEquals(1, input.readInt())
        assertEquals(1, input.readUnsignedByte())
        output.writeInt(13)
        output.writeByte(6)
        output.writeInt(0)
        output.writeInt(0)
        output.writeInt(payload.size)
        output.flush()
        assertEquals(9 + payload.size, input.readInt())
        assertEquals(7, input.readUnsignedByte())
        assertEquals(0, input.readInt())
        assertEquals(0, input.readInt())
        assertContentEquals(payload, ByteArray(payload.size).also(input::readFully))
    }
}
