package com.nuvio.app.features.discordrpc

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscordPresenceReliabilityTest {
    @Test
    fun refusesAndRetriesWithOptionalFieldsRemoved() = runBlocking {
        val pipe = ScriptedPipe(listOf("ERROR", "NULL"))
        val client = DiscordIpcClient("test") { pipe }
        assertTrue(client.connect())
        val activity = DiscordActivity(type = 3, name = "Title", details = "Title",
            assets = DiscordActivityAssets(largeImage = "https://example.invalid/a"))
        assertEquals(SetActivityResult.Applied, client.publishActivity(activity))
        assertEquals(2, pipe.activities.size)
        assertEquals("\"Title\"", pipe.activities.first().getValue("name").toString())
        assertNull(pipe.activities.last()["name"]?.jsonPrimitive?.contentOrNull)
        assertTrue(pipe.activities.last()["assets"] == null ||
            pipe.activities.last()["assets"].toString() == "null")
        client.disconnect()
    }

    @Test
    fun secondRefusalDoesNotReconnectOrRetryIndefinitely() = runBlocking {
        val pipe = ScriptedPipe(listOf("ERROR", "ERROR"))
        val client = DiscordIpcClient("test") { pipe }
        assertTrue(client.connect())
        assertEquals(SetActivityResult.Rejected,
            client.publishActivity(DiscordActivity(type = 3, name = "Title", details = "Title")))
        assertEquals(2, pipe.activities.size)
        client.disconnect()
    }

    @Test
    fun trimsFieldsWithoutSplittingSurrogatePairs() {
        assertEquals("x".repeat(126) + "…", ("x".repeat(126) + "\uD83D\uDE00B").toDiscordActivityText())
        assertEquals("x ", "x".toDiscordActivityText())
        assertNull(" ".toDiscordActivityText())
        assertNull(("https://example.invalid/" + "x".repeat(300)).toDiscordActivityImage())
        assertNull("data:image/png;base64,AAA".toDiscordActivityImage())
    }

    private class ScriptedPipe(private val replies: List<String>) : DiscordPipe {
        val activities = mutableListOf<kotlinx.serialization.json.JsonObject>()
        private var outgoingHeader = true
        private var response = ByteBuffer.allocate(0)

        override fun write(bytes: ByteArray) {
            if (outgoingHeader) {
                outgoingHeader = false
                return
            }
            outgoingHeader = true
            val payload = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            val reply = if ("cmd" !in payload) {
                """{"evt":"READY"}"""
            } else {
                activities += payload.getValue("args").jsonObject.getValue("activity").jsonObject
                val evt = if (replies[activities.lastIndex] == "ERROR") "\"ERROR\"" else "null"
                val nonce = payload.getValue("nonce").jsonPrimitive.toString()
                """{"cmd":"SET_ACTIVITY","evt":$evt,"nonce":$nonce}"""
            }.toByteArray(Charsets.UTF_8)
            response = ByteBuffer.allocate(8 + reply.size).order(ByteOrder.LITTLE_ENDIAN)
            response.putInt(1).putInt(reply.size).put(reply).flip()
        }

        override fun readFully(buffer: ByteArray) {
            response.get(buffer)
        }

        override fun close() = Unit
    }
}
