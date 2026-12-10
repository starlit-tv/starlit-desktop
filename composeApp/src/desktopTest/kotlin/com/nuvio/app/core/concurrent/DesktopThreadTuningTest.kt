package com.nuvio.app.core.concurrent

import com.nuvio.app.core.ui.desktopUiScaleForWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class DesktopThreadTuningTest {
    @Test
    fun lowPriorityDispatcherUsesDaemonThreadsBelowNormalPriority() = runBlocking {
        val dispatcher = createLowPriorityDispatcher(namePrefix = "test-low-prio", maxThreads = 1)
        try {
            val threadSnapshot = withContext(dispatcher) {
                Triple(
                    Thread.currentThread().name,
                    Thread.currentThread().isDaemon,
                    Thread.currentThread().priority,
                )
            }
            assertTrue(threadSnapshot.first.startsWith("test-low-prio-"))
            assertTrue(threadSnapshot.second)
            assertTrue(threadSnapshot.third < Thread.NORM_PRIORITY)
        } finally {
            (dispatcher as? ExecutorCoroutineDispatcher)?.close()
        }
    }

    @Test
    fun desktopUiScaleQuantizesSmallResizesAndPreservesReferenceScales() {
        assertEquals(1.18f, desktopUiScaleForWindow(1920f, 1020f))
        assertEquals(1.0f, desktopUiScaleForWindow(1536f, 816f))
        assertEquals(1.0f, desktopUiScaleForWindow(1280f, 680f))

        // Tiny 2px height jitter near ~1.05x must stay quantized to the same 0.01 step.
        val scaleA = desktopUiScaleForWindow(1400f, 861f)
        val scaleB = desktopUiScaleForWindow(1400f, 863f)
        assertEquals(scaleA, scaleB)
    }
}
