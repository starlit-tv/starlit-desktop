package com.nuvio.app.features.myanimelist

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Test
import kotlin.test.*

class MalRewatchLifecycleTest {
    private val title = MetaDetails(id = "mal:21", name = "Fixture", type = "series",
        videos = (1..2).map { MetaVideo(id = "ep$it", title = "Episode", season = 1, episode = it) })
    private val complete = MalPlaybackEvidence(100_000).record(0, 95_000)

    @Test fun startResumeFinishAndRetryAfterLostResponse(): Unit = runBlocking {
        val stored = mutableMapOf<String, String>()
        val patches = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var rewatching = false
        var count = 4
        var loseResponse = true
        server.createContext("/v2/anime/21") { request ->
            val patch = request.requestMethod == "PATCH"
            if (patch) {
                val body = request.requestBody.readBytes().toString(Charsets.UTF_8)
                patches += body
                if (body == "is_rewatching=true") rewatching = true
                else if (body == "is_rewatching=false&num_times_rewatched=5") {
                    rewatching = false
                    count = 5
                    if (loseResponse) {
                        loseResponse = false
                        request.sendResponseHeaders(503, -1)
                        request.close()
                        return@createContext
                    }
                }
            }
            val status = """{"status":"completed","score":9,"num_episodes_watched":2,"is_rewatching":$rewatching,"num_times_rewatched":$count}"""
            val bytes = (if (patch) status else """{"num_episodes":2,"my_list_status":$status}""").toByteArray()
            request.sendResponseHeaders(200, bytes.size.toLong())
            request.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            fun lifecycle() = MalRewatchLifecycle(stored::get, { key, value ->
                if (value == null) stored.remove(key) else stored[key] = value
            }, MalClient(api = "http://127.0.0.1:${server.address.port}/v2/"), Json)
            suspend fun begin(lifecycle: MalRewatchLifecycle, episode: Int) =
                assertNotNull(lifecycle.begin(21, "profile-key", "test-token", title, 1, episode, { true }, {}))
            var tracker = lifecycle()
            val first = begin(tracker, 1)
            assertEquals(listOf("is_rewatching=true"), patches.toList())
            assertEquals(MalCheckpointResult.CONTINUE, tracker.checkpoint(first, MalPlaybackEvidence(100_000).record(0, 45_000), 85))
            tracker = lifecycle() // simulate closing and reopening the app
            val resumed = begin(tracker, 1)
            assertEquals(first.attemptId, resumed.attemptId)
            assertEquals(MalCheckpointResult.STOP, tracker.checkpoint(resumed, MalPlaybackEvidence(100_000).record(45_000, 95_000), 85))
            val second = begin(tracker, 2)
            assertEquals(MalCheckpointResult.FINISH, tracker.checkpoint(second, complete, 85))
            assertFailsWith<MalHttpException> { tracker.finish(second, "test-token", { true }, {}) }
            // A restart after a successful write with a lost response must not start a new rewatch.
            val reopened = lifecycle()
            assertNull(reopened.begin(21, "profile-key", "test-token", title, 1, 2, { true }, {}))
            assertTrue(reopened.finish(second, "test-token", { true }, {}))
            assertTrue(tracker.finish(second, "test-token", { true }, {}))
            assertEquals(5, count)
            assertFalse(rewatching)
            assertEquals(listOf("is_rewatching=true", "is_rewatching=false&num_times_rewatched=5"), patches.toList())
            assertTrue(stored.isEmpty())
        } finally { server.stop(0) }
    }

    @Test fun cancelledOrInvalidatedAttemptCannotFinish() {
        val progress = MalRewatchProgress(baseline = 1, attemptId = "new")
        val lifecycle = MalRewatchLifecycle({ Json.encodeToString(MalRewatchProgress.serializer(), progress) },
            { _, _ -> error("stale attempt must not write") }, MalClient(), Json)
        val old = MalRewatchAttempt(21, "key", 1, "old", 2, 2)
        assertEquals(MalCheckpointResult.STOP, lifecycle.checkpoint(old, complete, 85))
    }
}
