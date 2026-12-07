package com.nuvio.app.features.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.app.core.ui.nuvioSwitchColors
import com.nuvio.app.core.ui.nuvio
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.addons.*
import com.nuvio.app.features.details.*
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchlater.WatchLaterRepository
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.features.streams.supportsStream
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import kotlinx.coroutines.*
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import java.io.File
import com.nuvio.app.core.ui.DesktopFileDialogs

internal actual object DownloadDesktopFeatures {
    actual fun verificationDispatcher(): CoroutineDispatcher = Dispatchers.IO
    private val store by lazy { DesktopStorage.store("desktop_download_preferences") }
    actual fun directory(): String? = store.getString("folder") ?: legacyDownloadsDirectory.also { it.mkdirs() }.absolutePath
    internal fun setDirectory(folder: File) {
        require(folder.isDirectory && folder.canWrite()) { "Choose an available writable folder" }
        store.putString("folder", folder.canonicalPath)
    }
    actual fun useImportedDirectory(path: String?) {
        // Importing an anonymous list must not change an account's own chosen destination.
        if (!store.getString("folder").isNullOrBlank()) return
        val folder = path?.takeIf { it.isNotBlank() }?.let(::File) ?: return
        if (folder.isDirectory && folder.canWrite()) setDirectory(folder)
    }
    actual fun reconcileKnownDownloads(items: List<DownloadItem>, path: String?, includeDiscovered: Boolean,
        verifyActive: () -> Boolean): List<DownloadItem> {
        val verified = items.map { item ->
            if (!verifyActive()) throw CancellationException("Saved download verification cancelled")
            // Only the item's saved task directory and verified owner/content proof
            // authorize a completed file. A legacy filename alone is insufficient.
            val playable = if (item.status == DownloadStatus.Completed)
                runCatching { recoverFinalDownload(item, verifyActive) }.getOrNull() else null
            if (!verifyActive()) throw CancellationException("Saved download verification cancelled")
            if (playable != null) {
                recordDesktopDownloadIdentity(item)
                item.copy(
                    localFileUri = playable.toURI().toString(),
                    downloadedBytes = playable.length(), totalBytes = playable.length(),
                    phase = null, bytesPerSecond = 0L, errorMessage = null,
                )
            } else {
                // The account may already have another preferred download directory.
                // Recover guest-owned files in their saved location before trying the
                // newly selected folder; never change the account's destination.
                recoverKnownDesktopDownload(item, item.destinationDirectory, verifyActive)
                    ?: recoverKnownDesktopDownload(item, path, verifyActive)
                    ?: item
            }
        }
        if (!includeDiscovered) return verified
        val byKey = linkedMapOf<String, DownloadItem>()
        val usedIds = mutableSetOf<String>()
        verified.forEach { item ->
            byKey.putIfAbsent(item.logicalContentKey, item)
            usedIds.add(item.id)
        }
        discoverDesktopDownloads(path).forEach { found ->
            if (!verifyActive()) throw CancellationException("Saved download verification cancelled")
            val previous = byKey[found.logicalContentKey]
            if (previous == null) {
                if (usedIds.add(found.id)) byKey[found.logicalContentKey] = found
            } else if (previous.status != DownloadStatus.Completed ||
                runCatching { recoverFinalDownload(previous) }.getOrNull() == null) {
                // The recovered item has a proof; never discard another live, playable record.
                if (previous.id == found.id || found.id !in usedIds) {
                    usedIds.remove(previous.id)
                    usedIds.add(found.id)
                    byKey[found.logicalContentKey] = found
                }
            }
        }
        return byKey.values.toList()
    }
    actual fun remove(item: DownloadItem, idle: Boolean) { requestDownloadRemoval(item) }
    actual suspend fun removeVerified(item: DownloadItem, expectedProfileId: Int): Boolean =
        removeVerifiedDesktopDownload(item, expectedProfileId)

    actual fun parallelDownloads(): Int = store.getInt("parallel")?.takeIf { it in ParallelDownloadChoices } ?: DefaultParallelDownloads
    actual fun setParallelDownloads(count: Int) {
        require(count in ParallelDownloadChoices)
        store.putInt("parallel", count)
        DownloadsRepository.onParallelLimitChanged()
    }

    internal fun autoDownloadWatchLater(profileId: Int = ProfileRepository.activeProfileId): Boolean =
        store.getBoolean(ProfileScopedKey.of("auto_download_watch_later", profileId)) ?: false

    internal fun setAutoDownloadWatchLater(enabled: Boolean, profileId: Int = ProfileRepository.activeProfileId) {
        store.putBoolean(ProfileScopedKey.of("auto_download_watch_later", profileId), enabled)
        WatchLaterRepository.onAutoDownloadPreferenceChanged(profileId, enabled)
    }

    /** The provider, quality and source type chosen last time, so the dialog opens on them. */
    internal fun lastSelection() = DownloadSourceSelection(
        providerId = store.getString("provider"),
        quality = store.getString("quality") ?: DownloadQuality.Highest,
        transport = store.getString("transport") ?: "Any",
    )
    internal fun saveSelection(selection: DownloadSourceSelection) {
        store.putString("provider", selection.providerId)
        store.putString("quality", selection.quality)
        store.putString("transport", selection.transport)
    }
}

/** The body of the Download settings dialog: where files go, how many run at once, and Watch Later downloads. */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal actual fun DownloadManagementControls() {
    val tokens = MaterialTheme.nuvio
    val scope = rememberCoroutineScope()
    val state by DownloadsRepository.uiState.collectAsState()
    val profileId = state.profileId ?: ProfileRepository.activeProfileId
    var autoWatchLater by remember(profileId) { mutableStateOf(DownloadDesktopFeatures.autoDownloadWatchLater(profileId)) }
    var folder by remember { mutableStateOf(DownloadDesktopFeatures.directory().orEmpty()) }
    var picking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var recoveredNotice by remember { mutableStateOf<String?>(null) }
    val openDirectoryError = stringResource(Res.string.downloads_open_directory_failed)
    val changeFolderError = stringResource(Res.string.downloads_settings_folder_failed)
    val saveSettingError = stringResource(Res.string.downloads_settings_save_failed)
    Column(Modifier.fillMaxWidth()) {
        DownloadSettingsRow(Icons.Rounded.Folder, stringResource(Res.string.downloads_settings_save_location),
            stringResource(Res.string.downloads_settings_location_hint)) {
            val pathShape = RoundedCornerShape(12.dp)
            Column(
                Modifier.fillMaxWidth().clip(pathShape).background(tokens.colors.textPrimary.copy(alpha = 0.05f))
                    .border(1.dp, tokens.colors.borderSubtle, pathShape).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(File(folder).name.ifBlank { folder }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                File(folder).parent?.let {
                    Text(compactFolderPath(it, maxLength = 52), style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DownloadsPillButton(stringResource(if (picking) Res.string.downloads_settings_choosing_folder else Res.string.downloads_settings_change_folder), null, enabled = !picking, onClick = {
                    picking = true
                    scope.launch {
                        try {
                            val selected = chooseDownloadFolder(folder)
                            if (selected != null) {
                                val recovered = withContext(Dispatchers.IO) {
                                    DownloadDesktopFeatures.setDirectory(selected)
                                    DownloadsRepository.recoverFromSelectedFolder()
                                }
                                recoveredNotice = if (recovered > 0)
                                    getString(Res.string.downloads_settings_recovered, recovered)
                                else getString(Res.string.downloads_settings_recovered_none)
                            }
                            folder = DownloadDesktopFeatures.directory().orEmpty()
                            error = null
                        } catch (e: Exception) { if (e is CancellationException) throw e; error = changeFolderError }
                        finally { picking = false }
                    }
                })
                DownloadsPillButton(stringResource(Res.string.downloads_open_directory), null, onClick = { scope.launch(Dispatchers.IO) {
                    if (!openDownloadDirectory(File(folder))) withContext(Dispatchers.Main) { error = openDirectoryError }
                } })
            }
        }
        HorizontalDivider(color = tokens.colors.borderSubtle)
        DownloadSettingsRow(Icons.Rounded.Speed, stringResource(Res.string.downloads_desktop_parallel_title),
            stringResource(Res.string.downloads_settings_parallel_hint)) {
            ParallelDownloadsControl()
        }
        HorizontalDivider(color = tokens.colors.borderSubtle)
        Row(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).toggleable(
                value = autoWatchLater,
                role = Role.Switch,
                onValueChange = { enabled ->
                    try {
                        DownloadDesktopFeatures.setAutoDownloadWatchLater(enabled, profileId)
                        autoWatchLater = enabled
                        error = null
                    } catch (e: Exception) { error = saveSettingError }
                },
            ).padding(vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DownloadSettingsIcon(Icons.Rounded.DownloadForOffline)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(Res.string.downloads_auto_watch_later_title), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(stringResource(Res.string.downloads_auto_watch_later_description),
                    style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
            }
            Switch(checked = autoWatchLater, onCheckedChange = null, colors = nuvioSwitchColors())
        }
        error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = tokens.colors.danger, modifier = Modifier.padding(top = 4.dp)) }
        recoveredNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted, modifier = Modifier.padding(top = 4.dp)) }
    }
}

/** One setting: an icon, its name and a hint, with its control underneath. */
@Composable
private fun DownloadSettingsRow(icon: ImageVector, title: String, hint: String, content: @Composable ColumnScope.() -> Unit) {
    val tokens = MaterialTheme.nuvio
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        DownloadSettingsIcon(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(hint, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
            }
            content()
        }
    }
}

@Composable
private fun DownloadSettingsIcon(icon: ImageVector) {
    val tokens = MaterialTheme.nuvio
    Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(tokens.colors.textPrimary.copy(alpha = 0.07f)),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tokens.colors.textSecondary, modifier = Modifier.size(20.dp))
    }
}

internal suspend fun chooseDownloadFolder(current: String): File? =
    DesktopFileDialogs.folder(getString(Res.string.downloads_desktop_choose_folder), current)

internal fun batchDownloadEpisodes(meta: MetaDetails, selectedIds: Set<String>, today: String): List<MetaVideo> =
    meta.videos.filter { downloadEpisodeKey(it) in selectedIds && it.id.isNotBlank() && it.isReleasedBy(today) }
        .distinctBy { Triple(it.id, it.season, it.episode) }
        .sortedWith(compareBy<MetaVideo> { it.season ?: 0 }.thenBy { it.episode ?: 0 }.thenBy { it.id })

internal fun downloadEpisodeKey(video: MetaVideo): String = "${video.season}|${video.episode}|${video.id}"

@Composable internal actual fun BatchDownloadAction(meta: MetaDetails, initialSeason: Int) {
    var visible by remember(meta.id) { mutableStateOf(false) }
    OutlinedButton(onClick = { visible = true }) {
        Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(if (meta.videos.isEmpty()) "Download for offline" else "Download episodes")
    }
    if (visible) BatchDownloadDialog(meta, initialSeason, onDismiss = { visible = false })
}
