package com.nuvio.app.features.myanimelist

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.airing.NativeAiring
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchorder.AnimeWatchOrderRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.awt.Desktop
import java.util.concurrent.ConcurrentHashMap

internal data class MalConnectionState(val profileId: Int = -1, val connected: Boolean = false,
    val username: String = "", val clientId: String = "", val busy: Boolean = false,
    val connecting: Boolean = false, val revision: Long = 0, val error: String? = null,
    val playbackUpdateThresholdPercent: Int = DefaultMalPlaybackUpdateThresholdPercent,
    val listRevision: Long = 0)

internal object MyAnimeListRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = DesktopStorage.store("myanimelist")
    private val json = Json { ignoreUnknownKeys = true }
    private val client = MalClient()
    private val rewatchLifecycle = MalRewatchLifecycle(store::getString, store::putString, client, json)
    private val mutex = Mutex()
    private val inferredMappingCache = ConcurrentHashMap<String, Int>()
    private val mutableState = MutableStateFlow(MalConnectionState())
    val state = mutableState.asStateFlow()
    @Volatile private var loadedProfile: Int? = null
    @Volatile private var generation = 0L
    @Volatile private var session: MalTokens? = null
    private var loadJob: Job? = null
    private var connectJob: Job? = null

    @Synchronized fun ensureLoaded() {
        val profile = ProfileRepository.activeProfileId
        if (loadedProfile == profile) return
        clearState()
        loadedProfile = profile
        val expected = generation
        mutableState.value = MalConnectionState(profileId = profile, revision = expected,
            clientId = store.getString("client_$profile").orEmpty(), busy = true,
            playbackUpdateThresholdPercent = normalizeMalPlaybackUpdateThresholdPercent(
                store.getString("playback_update_threshold_$profile")?.toIntOrNull()
                    ?: DefaultMalPlaybackUpdateThresholdPercent,
            ))
        loadJob = scope.launch {
            try {
                val payload = store.getString("tokens_$profile")
                val tokens = payload?.let { json.decodeFromString<MalTokens>(protectMalCredential(it, decrypt = true)) }
                val context = currentCoroutineContext()
                synchronized(this@MyAnimeListRepository) {
                    context.ensureActive()
                    if (isCurrent(profile, expected)) {
                        session = tokens
                        mutableState.value = mutableState.value.copy(connected = tokens != null,
                            busy = false, username = tokens?.username.orEmpty())
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { fail(profile, expected, "Reconnect MyAnimeList on this Windows account.") }
        }
    }

    @Synchronized fun clearState() {
        generation += 1
        loadJob?.cancel(); connectJob?.cancel()
        inferredMappingCache.clear()
        loadedProfile = null; session = null
        mutableState.value = MalConnectionState(revision = generation)
    }

    @Synchronized fun disconnect() {
        val profile = ProfileRepository.activeProfileId
        clearState()
        store.remove("tokens_$profile"); store.remove("username_$profile"); store.remove("sync_owner_$profile")
        store.remove("rewatch_epoch_$profile")
        ensureLoaded()
    }

    @Synchronized fun playbackUpdateThresholdPercent(): Int {
        ensureLoaded()
        return mutableState.value.playbackUpdateThresholdPercent
    }

    @Synchronized fun setPlaybackUpdateThresholdPercent(percent: Int) {
        ensureLoaded()
        val normalized = normalizeMalPlaybackUpdateThresholdPercent(percent)
        if (normalized == mutableState.value.playbackUpdateThresholdPercent) return
        val profile = ProfileRepository.activeProfileId
        store.putString("playback_update_threshold_$profile", normalized.toString())
        mutableState.value = mutableState.value.copy(playbackUpdateThresholdPercent = normalized)
    }

    @Synchronized fun connect(clientId: String, clientSecret: String = "") {
        ensureLoaded()
        require(clientId.matches(Regex("[A-Za-z0-9_-]{16,128}"))) { "Enter your MAL application's public client ID." }
        require(clientSecret.length <= 256 && clientSecret.none { it.isWhitespace() || it.isISOControl() }) {
            "Enter a valid MyAnimeList client secret, or leave it empty for App Type Other."
        }
        check(!mutableState.value.busy || mutableState.value.connecting) { "Wait for account loading to finish." }
        val previous = connectJob
        previous?.cancel()
        inferredMappingCache.clear()
        generation += 1
        val profile = ProfileRepository.activeProfileId
        val expected = generation
        store.putString("client_$profile", clientId)
        mutableState.value = mutableState.value.copy(busy = true, connecting = true,
            revision = expected, clientId = clientId, error = null)
        connectJob = scope.launch {
            try {
                // Wait for the previous callback listener to release the fixed loopback port.
                previous?.join()
                currentCoroutineContext().ensureActive()
                val (code, verifier) = awaitMalAuthorization(clientId) { Desktop.getDesktop().browse(it) }
                val exchanged = client.exchange(clientId, code, verifier, MAL_REDIRECT, clientSecret)
                // A temporary profile API outage must not discard successfully authorized tokens.
                val username = try { client.username(exchanged.accessToken) }
                    catch (e: CancellationException) { throw e }
                    catch (e: MalHttpException) { if (e.status == 401) throw e else "Connected" }
                    catch (_: Exception) { "Connected" }
                val tokens = exchanged.copy(username = username)
                persist(tokens, profile, expected, finishConnect = true)
            } catch (e: TimeoutCancellationException) {
                fail(profile, expected, "Sign-in timed out. Check that the MAL App Redirect URL is $MAL_REDIRECT, then try again.")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { fail(profile, expected, e.message ?: "MyAnimeList sign-in failed.") }
        }
    }

    @Synchronized fun cancelConnect() {
        if (!mutableState.value.connecting) return
        generation += 1
        connectJob?.cancel()
        mutableState.value = mutableState.value.copy(busy = false, connecting = false, revision = generation)
    }

    @Synchronized private fun fail(profile: Int, expected: Long, message: String) {
        if (isCurrent(profile, expected)) mutableState.value = mutableState.value.copy(
            busy = false, connecting = false, error = message)
    }

    private fun isCurrent(profile: Int, expected: Long) =
        generation == expected && ProfileRepository.activeProfileId == profile

    private suspend fun persist(tokens: MalTokens, profile: Int, expected: Long, finishConnect: Boolean = false, syncCloud: Boolean = true) {
        commitProtectedMalCredential(json.encodeToString(tokens), this,
            isCurrent = { isCurrent(profile, expected) },
            save = { encrypted ->
                store.putString("tokens_$profile", encrypted)
                session = tokens
                if (finishConnect) {
                    // A freshly connected MAL account must not inherit partial progress from
                    // a different account previously linked to this Starlit profile.
                    store.putString("rewatch_epoch_$profile", java.util.UUID.randomUUID().toString())
                }
                if (finishConnect) mutableState.value = mutableState.value.copy(
                    connected = true, username = tokens.username, busy = false, connecting = false)
            })
        val syncOwner = store.getString("sync_owner_$profile")
        if (syncCloud && !syncOwner.isNullOrBlank() && syncOwner == MalAccountSync.owner()) {
            try { MalAccountSync.push(tokens, profile) { isCurrent(profile, expected) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { fail(profile, expected, "MyAnimeList is saved locally. Retry syncing the connection to your TVs.") }
        }
    }

    suspend fun syncConnectionToAccount() {
        ensureLoaded()
        synchronized(this) { loadJob }?.join()
        mutex.withLock {
            val profile = ProfileRepository.activeProfileId
            val expected = generation
            val tokens = session ?: error("Connect MyAnimeList first.")
            val owner = MalAccountSync.push(tokens, profile) { isCurrent(profile, expected) }
            if (isCurrent(profile, expected)) store.putString("sync_owner_$profile", owner)
        }
    }

    private suspend fun <T> authorized(
        expectedProfileId: Int? = null, expectedGeneration: Long? = null, action: suspend (String) -> T,
    ): T {
        val (profile, expected, loading) = synchronized(this) {
            ensureLoaded()
            check(!mutableState.value.connecting) { "Wait for MyAnimeList sign-in to finish." }
            Triple(ProfileRepository.activeProfileId, generation, loadJob)
        }
        check((expectedProfileId == null || profile == expectedProfileId) &&
            (expectedGeneration == null || expected == expectedGeneration)) {
            "Account changed; retry from the current profile."
        }
        loading?.join()
        return mutex.withLock {
            check(isCurrent(profile, expected)) { "Account changed; retry from the current profile." }
            val cloudOwner = store.getString("sync_owner_$profile")
            if (!cloudOwner.isNullOrBlank() && cloudOwner == MalAccountSync.owner()) {
                try {
                    val remote = MalAccountSync.pull(profile, cloudOwner) { isCurrent(profile, expected) }
                    if (remote != null && remote.clientId == session?.clientId) {
                        persist(remote, profile, expected, syncCloud = false)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Retain the locally protected session while offline. */ }
            }
            var tokens = session ?: error("Connect MyAnimeList in Settings → Tracking first.")
            if (tokens.expiresAt - System.currentTimeMillis() < 60_000) {
                tokens = client.refresh(tokens); persist(tokens, profile, expected)
            }
            val result = try { action(tokens.accessToken) }
            catch (e: MalHttpException) {
                if (e.status != 401) throw e
                tokens = client.refresh(tokens); persist(tokens, profile, expected)
                action(tokens.accessToken)
            }
            currentCoroutineContext().ensureActive()
            check(isCurrent(profile, expected)) { "Account changed; retry from the current profile." }
            result
        }
    }

    suspend fun listStatus(id: Int) = authorized { client.listStatus(id, it) }
    suspend fun update(
        id: Int, status: MalStatus? = null, score: Int? = null, isRewatching: Boolean? = null,
        watchedEpisodes: Int? = null, numTimesRewatched: Int? = null,
    ) = authorized { token ->
        val progressKey = rewatchProgressKey(ProfileRepository.activeProfileId, id)
        val updated = client.update(id, token, status, score, isRewatching, watchedEpisodes, numTimesRewatched)
        if (status != null || isRewatching != null || numTimesRewatched != null || watchedEpisodes != null) {
            store.remove(progressKey)
        }
        updated
    }
    suspend fun update(id: Int, patch: MalListPatch) =
        update(id, patch.status, patch.score, patch.isRewatching, patch.watchedEpisodes, patch.numTimesRewatched)
    suspend fun remove(
        id: Int,
        expectedProfileId: Int = ProfileRepository.activeProfileId,
        expectedGeneration: Long? = null,
        expectedUsername: String? = null,
    ) = authorized(expectedProfileId, expectedGeneration) {
        // Authorization may refresh or pull synchronized credentials before the write.
        check((expectedGeneration == null || isCurrent(expectedProfileId, expectedGeneration)) &&
            (expectedUsername == null || session?.username == expectedUsername)) {
            "Account changed; retry from the current profile."
        }
        val progressKey = rewatchProgressKey(expectedProfileId, id)
        client.remove(id, it)
        store.remove(progressKey)
    }
    suspend fun animeStatistics() = authorized { client.animeStatistics(it) }
    suspend fun animeList(status: MalStatus? = null, offset: Int = 0, sort: MalListSort = MalListSort.UPDATED) =
        authorized { client.animeList(it, status, offset, sort = sort) }

    suspend fun search(name: String) = authorized { client.search(name, it) }

    private fun rewatchProgressKey(profile: Int, id: Int) =
        "rewatch_progress_${profile}_${store.getString("rewatch_epoch_$profile").orEmpty()}_$id"

    /** Complete an active MAL rewatch once; never count an interrupted/cancelled rewatch. */
    suspend fun finishRewatch(id: Int): MalListStatus = authorized { token ->
        val progressKey = rewatchProgressKey(ProfileRepository.activeProfileId, id)
        val current = client.listStatus(id, token) ?: error("This title is not on your MyAnimeList.")
        val completed = current.withCompletedRewatch()
        if (completed == current) return@authorized current
        val updated = client.update(
            id, token, isRewatching = false, numTimesRewatched = completed.numTimesRewatched,
        )
        store.remove(progressKey)
        updated
    }

    /** Start once for real playback; subsequent checkpoints are bound to that attempt. */
    suspend fun openRewatchPlayback(
        meta: MetaDetails, playbackProfileId: Int, seasonNumber: Int?, episodeNumber: Int?,
    ): MalRewatchPlaybackSession? {
        if (ProfileRepository.activeProfileId != playbackProfileId) return null
        ensureLoaded()
        synchronized(this) { loadJob }?.join()
        val expected = generation
        if (!isCurrent(playbackProfileId, expected) || !state.value.connected) return null
        val id = resolveId(meta) ?: return null
        val current = { isCurrent(playbackProfileId, expected) }
        val changed = { invalidateRewatchList(playbackProfileId, expected) }
        val attempt = authorized(playbackProfileId, expected) { token ->
            rewatchLifecycle.begin(id, rewatchProgressKey(playbackProfileId, id), token, meta,
                seasonNumber, episodeNumber, current, changed)
        } ?: return null
        return MalRewatchPlaybackSession { evidence ->
            checkpointRewatch(playbackProfileId, expected, attempt, evidence)
        }
    }

    private suspend fun checkpointRewatch(
        profile: Int, expected: Long, attempt: MalRewatchAttempt, evidence: MalPlaybackEvidence,
    ): Boolean {
        val current = { isCurrent(profile, expected) }
        val result = mutex.withLock {
            if (!current()) return true
            rewatchLifecycle.checkpoint(attempt, evidence, state.value.playbackUpdateThresholdPercent)
        }
        return when (result) {
            MalCheckpointResult.CONTINUE -> false
            MalCheckpointResult.STOP -> true
            MalCheckpointResult.FINISH -> authorized(profile, expected) { token ->
                rewatchLifecycle.finish(attempt, token, current) { invalidateRewatchList(profile, expected) }
            }
        }
    }

    @Synchronized private fun invalidateRewatchList(profile: Int, expected: Long) {
        if (isCurrent(profile, expected)) {
            mutableState.value = mutableState.value.copy(listRevision = mutableState.value.listRevision + 1)
        }
    }

    suspend fun resolveId(meta: MetaDetails): Int? {
        val profile = ProfileRepository.activeProfileId
        val manualKey = "mapping_" + profile + "_" + meta.type + ":" + meta.id
        store.getString(manualKey)?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        val malLink = Regex("""^https?://(?:www\.)?myanimelist\.net/anime/(\d+)(?:[/?#].*)?$""", RegexOption.IGNORE_CASE)
        meta.links.firstNotNullOfOrNull {
            malLink.find(it.url)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { id -> id > 0 }
        }?.let { return it }
        val cacheKey = profile.toString() + ":" + meta.type + ":" + meta.id + ":" +
            meta.name + ":" + meta.releaseInfo.orEmpty()
        inferredMappingCache[cacheKey]?.let { return it }

        // Identity mappings are more reliable than title matching, and are time bounded.
        val nativeId = try {
            withTimeoutOrNull(3_000L) { NativeAiring.client.resolveMalId(meta.id) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (nativeId != null) {
            inferredMappingCache[cacheKey] = nativeId
            return nativeId
        }
        if (!isLikelyMyAnimeListAnime(meta)) return null
        val crosswalkId = try {
            withTimeoutOrNull(4_000L) { AnimeWatchOrderRepository.resolveMalId(meta) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (crosswalkId != null) {
            inferredMappingCache[cacheKey] = crosswalkId
            return crosswalkId
        }

        // A title/alias is auto-linked only when its MAL metadata is unambiguous.
        ensureLoaded()
        synchronized(this) { loadJob }?.join()
        if (ProfileRepository.activeProfileId != profile || !state.value.connected) return null
        val matchedId = withTimeoutOrNull(9_000L) {
            authorized(expectedProfileId = profile) { token ->
                matchMalSearchCandidate(meta, client.search(meta.name, token, limit = 30))
            }
        }
        if (matchedId != null && ProfileRepository.activeProfileId == profile) {
            inferredMappingCache[cacheKey] = matchedId
        }
        return matchedId
    }

    fun link(meta: MetaDetails, id: Int) {
        require(id > 0)
        store.putString("mapping_${ProfileRepository.activeProfileId}_${meta.type}:${meta.id}", id.toString())
    }
}
internal actual fun clearMyAnimeListState() = MyAnimeListRepository.clearState()
