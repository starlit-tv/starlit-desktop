package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.tabular
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailsHero(item: DownloadItem, canManage: Boolean, onPlay: (DownloadItem) -> Unit, onDelete: (String) -> Unit) {
    val tokens = MaterialTheme.nuvio
    val state = item.visualState()
    val openFolderFailed = stringResource(Res.string.downloads_open_directory_failed)
    val primary: @Composable () -> Unit = {
        when (item.status) {
            DownloadStatus.Downloading -> DownloadsPillButton(stringResource(Res.string.compose_action_pause), Icons.Rounded.Pause,
                { DownloadsRepository.pauseDownload(item.id) }, emphasized = true)
            DownloadStatus.Paused -> DownloadsPillButton(stringResource(Res.string.action_resume), Icons.Rounded.PlayArrow,
                { DownloadsRepository.resumeDownload(item.id) }, emphasized = true)
            DownloadStatus.Failed -> DownloadsPillButton(stringResource(Res.string.action_retry), Icons.Rounded.Refresh,
                { DownloadsRepository.retryDownload(item.id) }, emphasized = true)
            DownloadStatus.Completed -> DownloadsPillButton(stringResource(Res.string.action_play), Icons.Rounded.PlayArrow,
                { onPlay(item) }, enabled = item.isPlayable, emphasized = true)
        }
    }
    val secondary: @Composable () -> Unit = {
        DownloadsPillButton(stringResource(Res.string.downloads_open_directory), Icons.Rounded.FolderOpen, {
            if (!DownloadsPlatformDownloader.openDownloadsDirectory()) NuvioToastController.show(openFolderFailed)
        })
        if (canManage) DownloadsPillButton(stringResource(Res.string.action_remove), Icons.Rounded.Delete, { onDelete(item.id) }, destructive = true)
    }
    val info: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                DownloadStatusPill(item)
                Text(sourceSummary(item), style = MaterialTheme.typography.labelLarge, color = tokens.colors.textMuted, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            Text(item.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            item.episodeLine()?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge, color = tokens.colors.textSecondary, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            val total = item.totalBytes?.takeIf { it > 0L }
            if (total != null && item.status != DownloadStatus.Failed) {
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    DownloadsProgressTrack(item.progressFraction, state.color(), Modifier.weight(1f), height = 10.dp)
                    Text(stringResource(Res.string.downloads_details_percent, (item.progressFraction * 100).toInt()), style = MaterialTheme.typography.titleLarge.tabular,
                        fontWeight = FontWeight.Bold)
                }
            }
            Text(
                queueStatusLine(item, null),
                style = MaterialTheme.typography.bodyMedium,
                color = if (item.status == DownloadStatus.Failed) tokens.colors.danger else tokens.colors.textMuted,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 860.dp
        val roomForThumbnail = maxWidth >= 560.dp
        DownloadsCard(Modifier.fillMaxWidth(), padding = PaddingValues(20.dp)) {
            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Thumbnail(item.episodeThumbnail ?: item.background ?: item.poster, Modifier.size(width = 288.dp, height = 162.dp))
                    info(Modifier.weight(1f))
                    Column(Modifier.widthIn(min = 180.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        primary(); secondary()
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (roomForThumbnail) {
                        Thumbnail(item.episodeThumbnail ?: item.background ?: item.poster, Modifier.size(width = 192.dp, height = 108.dp))
                    }
                    info(Modifier.weight(1f))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    primary(); secondary()
                }
            }
        }
    }
}


/** "P2P · Torrentio" or "Direct · Provider", for the details heading. */
@Composable
private fun sourceSummary(item: DownloadItem): String =
    listOfNotNull(if (item.isTorrent) "P2P" else stringResource(Res.string.downloads_details_direct), item.providerName.takeIf { it.isNotBlank() }).joinToString("  ·  ")
