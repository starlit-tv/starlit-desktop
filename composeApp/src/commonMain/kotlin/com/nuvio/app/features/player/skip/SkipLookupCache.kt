package com.nuvio.app.features.player.skip

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Bounded, process-local cache shared by the internal and external players. */
internal class SkipLookupCache<K, V>(
    private val clock: TimeSource = TimeSource.Monotonic,
    private val capacity: Int = 200,
) {
    init { require(capacity > 0) }
    private data class Entry<V>(val value: V, val created: TimeMark, val ttl: Duration)

    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<K, Entry<V>>()

    operator fun get(key: K): V? = synchronized(lock) {
        val entry = entries[key] ?: return@synchronized null
        if (entry.created.elapsedNow() >= entry.ttl) {
            entries.remove(key)
            null
        } else entry.value
    }

    fun put(key: K, value: V, ttl: Duration = 30.minutes) = synchronized(lock) {
        entries.remove(key)
        if (entries.size >= capacity) entries.remove(entries.keys.first())
        entries[key] = Entry(value, clock.markNow(), ttl)
    }

    fun clear() = synchronized(lock) { entries.clear() }
}

internal val incompleteSkipLookupTtl = 30.seconds
