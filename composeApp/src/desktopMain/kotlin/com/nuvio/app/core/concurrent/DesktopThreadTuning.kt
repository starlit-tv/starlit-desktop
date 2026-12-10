package com.nuvio.app.core.concurrent

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

private val uiPriorityBoosted = AtomicBoolean(false)

/**
 * Raises the Swing/Compose EDT priority once so UI input, layout, and rendering preempt
 * background workers when the machine is under CPU load.
 */
internal fun boostDesktopUiThreadPriority() {
    if (!uiPriorityBoosted.compareAndSet(false, true)) return
    runCatching {
        SwingUtilities.invokeLater {
            runCatching {
                val target = (Thread.NORM_PRIORITY + 2).coerceAtMost(Thread.MAX_PRIORITY)
                if (Thread.currentThread().priority < target) {
                    Thread.currentThread().priority = target
                }
            }
        }
    }
}

/**
 * Creates a bounded daemon thread pool running below normal priority so image decoding,
 * rescaling, and GIF rasterization do not starve the UI thread or media playback.
 */
internal fun createLowPriorityDispatcher(
    namePrefix: String,
    maxThreads: Int,
    priority: Int = (Thread.NORM_PRIORITY - 2).coerceAtLeast(Thread.MIN_PRIORITY),
): CoroutineDispatcher {
    val threads = maxThreads.coerceAtLeast(1)
    val clampedPriority = priority.coerceIn(Thread.MIN_PRIORITY, Thread.MAX_PRIORITY)
    val counter = AtomicInteger(1)
    val factory = ThreadFactory { runnable ->
        Thread(runnable, "$namePrefix-${counter.getAndIncrement()}").apply {
            isDaemon = true
            this.priority = clampedPriority
        }
    }
    val executor = ThreadPoolExecutor(
        threads,
        threads,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
        factory,
    ).apply {
        allowCoreThreadTimeOut(true)
    }
    return executor.asCoroutineDispatcher()
}
