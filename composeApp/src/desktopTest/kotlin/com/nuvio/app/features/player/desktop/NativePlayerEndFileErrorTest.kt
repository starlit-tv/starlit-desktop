package com.nuvio.app.features.player.desktop

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativePlayerEndFileErrorTest {
    @Test
    fun retriesRejectedBrowserAgentOnceAndReportsTheSecondFailure() {
        val starts = List(2) { CountDownLatch(1) }
        val sinks = List(2) { AtomicReference<NativePlayerEventSink>() }
        val sentHeaders = List(2) { AtomicReference<Array<String>>() }
        val creates = AtomicInteger()
        val messages = mutableListOf<String?>()
        val controller = NativePlayerController(
            host = NativePlayerHost(),
            nativeCreate = { _, _, headers, _, _, _, _, _, _, sink ->
                val index = creates.getAndIncrement()
                if (index < starts.size) {
                    sentHeaders[index].set(headers)
                    sinks[index].set(sink)
                    starts[index].countDown()
                }
                41L + index
            },
            nativeDispose = {},
            isHostDisplayable = { true },
            resolveHostView = { 1L },
            playbackErrorMessage = { "Localized failure" },
        )
        try {
            controller.attach(
                sourceUrl = "https://example.invalid/video",
                sourceHeaders = mapOf("User-Agent" to "Mozilla/5.0"),
                playWhenReady = true,
                initialPositionMs = 0L,
                decoderPriority = 0,
                nvidiaRtxSuperResolutionEnabled = false,
                onError = { messages += it },
            )
            assertTrue(starts[0].await(5, TimeUnit.SECONDS))
            checkNotNull(sinks[0].get()).apply {
                onPlayerEvent("mpvHttpStatus", 403.0)
                onPlayerEvent("mpvEndFileError", -13.0)
            }
            assertTrue(starts[1].await(5, TimeUnit.SECONDS))
            assertTrue(sentHeaders[0].get().any { it.contains("Mozilla/5.0") })
            assertTrue(sentHeaders[1].get().any { it.contains("StarlitPlayer/1.0") })
            checkNotNull(sinks[1].get()).apply {
                onPlayerEvent("mpvHttpStatus", 428.0)
                onPlayerEvent("mpvEndFileError", -13.0)
                onPlayerEvent("mpvEndFileError", -13.0)
            }
            SwingUtilities.invokeAndWait {}
            assertEquals(2, creates.get())
            assertEquals(listOf<String?>("Localized failure (HTTP 428)"), messages)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun acceptsOnlyOneAsynchronousErrorFromTheCurrentSource() {
        val sinks = (1..2).map { AtomicReference<NativePlayerEventSink>() }
        val hdrPreferences = (1..2).map { AtomicReference<Boolean>() }
        val started = (1..2).map { CountDownLatch(1) }
        val releaseNative = (1..2).map { CountDownLatch(1) }
        val messages = mutableListOf<String>()
        val controller = NativePlayerController(
            host = NativePlayerHost(),
            nativeCreate = { _, uri, _, _, _, _, _, _, hdrEnabled, sink ->
                val index = if (uri.endsWith("/old")) 0 else 1
                sinks[index].set(sink)
                hdrPreferences[index].set(hdrEnabled)
                started[index].countDown()
                releaseNative[index].await(5, TimeUnit.SECONDS)
                41L + index
            },
            nativeDispose = {},
            isHostDisplayable = { true },
            resolveHostView = { 1L },
            playbackErrorMessage = { "Localized failure" },
        )
        fun attach(path: String) = controller.attach(
            sourceUrl = "https://example.invalid/" + path,
            sourceHeaders = emptyMap(),
            playWhenReady = true,
            initialPositionMs = 0L,
            decoderPriority = 0,
            nvidiaRtxSuperResolutionEnabled = false,
            nvidiaRtxHdrEnabled = path == "current",
            onError = { messages += path + ": " + it },
        )
        fun report(index: Int) = checkNotNull(sinks[index].get()).onPlayerEvent("mpvEndFileError", -13.0)

        try {
            attach("old")
            assertTrue(started[0].await(2, TimeUnit.SECONDS))
            controller.dispose()
            attach("current")
            report(0)
            releaseNative[0].countDown()
            assertTrue(started[1].await(2, TimeUnit.SECONDS))
            assertEquals(listOf(false, true), hdrPreferences.map { it.get() })
            report(1)
            report(1)
            SwingUtilities.invokeAndWait {}
            assertEquals(listOf("current: Localized failure"), messages)

            controller.releaseBeforeNavigation {}
            report(1)
            SwingUtilities.invokeAndWait {}
            assertEquals(listOf("current: Localized failure"), messages)
        } finally {
            controller.dispose()
            releaseNative.forEach { it.countDown() }
        }
    }
    @Test
    fun ignoresTheFirstErrorIfThePlayerHasAlreadyBeenReleased() {
        val sink = AtomicReference<NativePlayerEventSink>()
        val started = CountDownLatch(1)
        val releaseNative = CountDownLatch(1)
        val messages = mutableListOf<String?>()
        val controller = NativePlayerController(
            host = NativePlayerHost(),
            nativeCreate = { _, _, _, _, _, _, _, _, _, eventSink ->
                sink.set(eventSink)
                started.countDown()
                releaseNative.await(5, TimeUnit.SECONDS)
                42L
            },
            nativeDispose = {},
            isHostDisplayable = { true },
            resolveHostView = { 1L },
            playbackErrorMessage = { "Localized failure" },
        )
        try {
            controller.attach(
                sourceUrl = "https://example.invalid/current",
                sourceHeaders = emptyMap(),
                playWhenReady = true,
                initialPositionMs = 0L,
                decoderPriority = 0,
                nvidiaRtxSuperResolutionEnabled = false,
                onError = { messages += it },
            )
            assertTrue(started.await(2, TimeUnit.SECONDS))
            controller.releaseBeforeNavigation {}
            checkNotNull(sink.get()).onPlayerEvent("mpvEndFileError", -13.0)
            SwingUtilities.invokeAndWait {}
            assertTrue(messages.isEmpty())
        } finally {
            controller.dispose()
            releaseNative.countDown()
        }
    }
}
