package com.nuvio.app.features.player.skip

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.profiles.ProfileRepository
import java.util.concurrent.atomic.AtomicLong

internal object DesktopFingerprintScope {
    private val generation = AtomicLong()
    private val cache by lazy {
        val store = DesktopStorage.store("nuvio_local_fingerprints")
        FingerprintCache({ store.getString("fingerprints-v1") }, { store.putProtectedString("fingerprints-v1", it) })
    }

    data class Session(val scope: String, val profileId: Int, val generation: Long) {
        fun current(): Boolean = generation == DesktopFingerprintScope.generation.get() &&
            ProfileRepository.activeProfileId == profileId && scope == scopeFor(profileId)
    }

    fun open(profileId: Int): Session? {
        if (ProfileRepository.activeProfileId != profileId) return null
        return Session(scopeFor(profileId) ?: return null, profileId, generation.get())
    }

    fun exact(session: Session, key: FingerprintKey, durationMs: Long): FingerprintWindow? =
        synchronized(this) { if (session.current()) cache.exact(key, durationMs) else null }

    fun neighbors(session: Session, key: FingerprintKey): List<FingerprintWindow> =
        synchronized(this) { if (session.current()) cache.neighbors(key) else emptyList() }

    fun remember(session: Session, window: FingerprintWindow) = synchronized(this) {
        if (session.current()) cache.put(window, session::current)
    }

    fun invalidate() = synchronized(this) { generation.incrementAndGet() }

    fun deleteProfile(profileId: Int) = synchronized(this) {
        generation.incrementAndGet()
        scopeFor(profileId)?.let(cache::removeScope)
    }

    private fun scopeFor(profileId: Int): String? {
        val state = AuthRepository.state.value as? AuthState.Authenticated ?: return null
        val profile = ProfileRepository.state.value.profiles.firstOrNull { it.profileIndex == profileId }
            ?: return null
        return fingerprintDigest("fingerprint-profile-v1", state.userId, profileId.toString(),
            profile.id, profile.createdAt)
    }
}
