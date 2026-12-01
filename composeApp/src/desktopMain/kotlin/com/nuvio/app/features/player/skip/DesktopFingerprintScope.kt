package com.nuvio.app.features.player.skip

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.profiles.ProfileRepository
import java.util.concurrent.atomic.AtomicLong

internal object DesktopFingerprintScope {
    private val generation = AtomicLong()
    private val imported = ImportedFingerprintReferences()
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

    fun openTransfer(): Session? {
        val profile = ProfileRepository.state.value.activeProfile ?: return null
        val scope = scopeFor(profile.profileIndex, portableOnly = true) ?: return null
        return open(profile.profileIndex)?.takeIf { it.scope == scope }
    }

    private fun Session.canTransfer(): Boolean = current() && openTransfer() == this

    fun exportReferences(session: Session): PortableFingerprintTransfer.Export? = synchronized(this) {
        if (!session.canTransfer()) return@synchronized null
        PortableFingerprintTransfer.encrypt(session.scope, cache.exportable(session.scope), System.currentTimeMillis())
            ?.takeIf { session.canTransfer() }
    }

    fun importReferences(session: Session, file: ByteArray, key: String, stillCurrent: () -> Boolean): Int? {
        if (!session.canTransfer() || !stillCurrent()) return null
        val payload = PortableFingerprintTransfer.decrypt(file, key, session.scope, System.currentTimeMillis())
            ?: return null
        return synchronized(this) {
            if (session.canTransfer()) imported.merge(session.scope, payload, stillCurrent) else null
        }
    }

    fun importedNeighbors(session: Session, key: FingerprintKey): List<FingerprintWindow> = synchronized(this) {
        if (session.canTransfer() && key.scope == session.scope) imported.neighbors(key) else emptyList()
    }

    fun exact(session: Session, key: FingerprintKey, durationMs: Long): FingerprintWindow? =
        synchronized(this) { if (session.current() && key.scope == session.scope) cache.exact(key, durationMs) else null }

    fun neighbors(session: Session, key: FingerprintKey): List<FingerprintWindow> =
        synchronized(this) { if (session.current() && key.scope == session.scope) cache.neighbors(key) else emptyList() }

    fun remember(session: Session, window: FingerprintWindow) = synchronized(this) {
        if (session.current() && window.key.scope == session.scope) cache.put(window, session::current)
    }

    fun invalidate() = synchronized(this) {
        generation.incrementAndGet()
        imported.clear()
    }

    fun deleteProfile(profileId: Int) = synchronized(this) {
        invalidate()
        scopeFor(profileId)?.let(cache::removeScope)
    }

    private fun scopeFor(profileId: Int, portableOnly: Boolean = false): String? {
        val state = AuthRepository.state.value as? AuthState.Authenticated ?: return null
        val profile = ProfileRepository.state.value.profiles.firstOrNull { it.profileIndex == profileId }
            ?: return null
        return fingerprintProfileIdentity(ServerConfigurationRepository.active.value.backendUrl,
            state.userId, state.isAnonymous, profileId, profile.userId, profile.id, profile.createdAt, portableOnly)
    }
}
