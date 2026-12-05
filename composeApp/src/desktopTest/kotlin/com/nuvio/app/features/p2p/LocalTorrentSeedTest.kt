package com.nuvio.app.features.p2p

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LocalTorrentSeedTest {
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
        val url = seed.torrentUrl.substringBeforeLast('/') + "/announce?port=$port&event=$event"
        URI(url).toURL().openStream().use { it.readBytes() }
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
