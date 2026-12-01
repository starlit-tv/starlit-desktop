package com.nuvio.app.features.player.skip

import kotlin.math.abs

/** In-memory only; never used for exact hits, exports or trusted timestamp decisions. */
internal class ImportedFingerprintReferences(private val clock: () -> Long = System::currentTimeMillis) {
    private var scope: String? = null
    private var entries = emptyList<FingerprintWindow>()
    private val received = LinkedHashMap<String, Long>()

    @Synchronized
    fun merge(expectedScope: String, payload: PortableFingerprintTransfer.Import, stillCurrent: () -> Boolean = { true }): Int? {
        val now = clock()
        if (!stillCurrent() || payload.scope != expectedScope || payload.issuedAt !in 1..now ||
            now - payload.issuedAt > PortableFingerprintTransfer.MAX_TRANSFER_AGE_MS ||
            payload.windows.isEmpty() || payload.windows.size > PortableFingerprintTransfer.MAX_WINDOWS ||
            payload.windows.any { it.key.scope != expectedScope || it.anchor != null ||
                !it.valid() || it.createdAtMs > payload.issuedAt ||
                !PortableFingerprintTransfer.fresh(it.createdAtMs, now) }) return null
        activate(expectedScope)
        prune(now)
        if (payload.id in received) return 0
        // Never evict a live replay identifier simply to admit another import.
        if (received.size >= 64) return null
        val unique = payload.windows.distinctBy { it.key }.filter { candidate ->
            entries.none { it.key == candidate.key }
        }
        if (!stillCurrent()) return null
        entries = (unique + entries).take(FingerprintCache.MAX_ENTRIES)
        received[payload.id] = payload.issuedAt
        return unique.size
    }

    @Synchronized
    fun neighbors(key: FingerprintKey): List<FingerprintWindow> {
        activate(key.scope)
        prune(clock())
        return entries.filter {
            it.key.series == key.series && it.key.tail == key.tail && it.key.audioOrdinal == key.audioOrdinal &&
                it.key.episode != key.episode && abs(it.key.episode - key.episode) <= 3
        }.sortedWith(compareBy<FingerprintWindow> { abs(it.key.episode - key.episode) }.thenByDescending { it.createdAtMs })
            .distinctBy { it.key.episode }.distinctBy { it.key.source }.take(4)
    }

    @Synchronized
    fun clear() {
        scope = null
        entries = emptyList()
        received.clear()
    }

    private fun activate(expectedScope: String) {
        if (scope != expectedScope) {
            clear()
            scope = expectedScope
        }
    }

    private fun prune(now: Long) {
        entries = entries.filter { PortableFingerprintTransfer.fresh(it.createdAtMs, now) }
        received.entries.removeIf { it.value !in 1..now ||
            now - it.value > PortableFingerprintTransfer.MAX_TRANSFER_AGE_MS }
    }
}

/** Imported audio is evaluated only if local detection did not already find an interval. */
internal fun resolveWithImportedReferences(
    current: FingerprintWindow,
    local: List<FingerprintWindow>,
    imported: List<FingerprintWindow>,
): SkipInterval? {
    FingerprintConsensus.resolve(current, local)?.let { return it }
    if (imported.isEmpty()) return null
    return FingerprintConsensus.resolve(current, local + imported.map { it.copy(anchor = null) })
        ?.copy(provider = LOCAL_FINGERPRINT_PROVIDER)
}
