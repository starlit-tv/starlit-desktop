package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/** Below this width rows drop their artwork so the titles and controls keep room. */
private val CompactRowWidth = 640.dp

/** Narrowest a library card gets before the grid drops a column. */
private val LibraryCardMinWidth = 380.dp

/** Cards in even columns that fill the width; the last row keeps its gaps. */
@Composable
internal fun <T> LibraryGrid(entries: List<T>, card: @Composable (T, Modifier) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp)) {
        val gap = 14.dp
        val columns = ((maxWidth + gap) / (LibraryCardMinWidth + gap)).toInt().coerceIn(1, 3)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            entries.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { entry -> card(entry, Modifier.weight(1f)) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** A finished show or movie: poster, size and its play actions. */
@Composable
internal fun LibraryCard(
    modifier: Modifier,
    title: String,
    detail: String,
    secondary: String?,
    art: String?,
    selection: ToggleableState,
    selectionLabel: String,
    selecting: Boolean,
    onClick: () -> Unit,
    onToggle: () -> Unit,
    primaryLabel: String?,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: () -> Unit = {},
    onDelete: (() -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val checked = selection != ToggleableState.Off
    val posterHeight = 150.dp
    Row(
        modifier = modifier
            .clip(DownloadsCardShape)
            .background(tokens.colors.textPrimary.copy(alpha = if (checked) 0.08f else if (hovered) 0.06f else 0.04f))
            .border(1.dp, if (checked) tokens.colors.accent.copy(alpha = 0.5f) else tokens.colors.borderSubtle, DownloadsCardShape)
            .hoverable(interaction)
            .clickable(onClick = onClick)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier.size(width = 100.dp, height = posterHeight).clip(RoundedCornerShape(12.dp))
                .background(tokens.colors.textPrimary.copy(alpha = 0.06f)),
        ) {
            if (art != null) {
                NuvioAsyncImage(model = art, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Text(title.take(1).uppercase(), modifier = Modifier.align(Alignment.Center), style = MaterialTheme.typography.displaySmall,
                    color = tokens.colors.textMuted)
            }
            // Always in the tree so it stays reachable; shown on hover or while picking items.
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .alpha(if (hovered || selecting || checked) 1f else 0f)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
            ) {
                TriStateCheckbox(
                    state = selection,
                    onClick = onToggle,
                    modifier = Modifier.semantics { contentDescription = selectionLabel },
                    colors = downloadsCheckboxColors(uncheckedOnArt = true),
                )
            }
        }
        Column(Modifier.weight(1f).height(posterHeight).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary, maxLines = 1)
            secondary?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                primaryLabel?.let { DownloadsPillButton(it, Icons.Rounded.PlayArrow, onPrimary, emphasized = true) }
                secondaryLabel?.let { DownloadsPillButton(it, null, onSecondary) }
                if (onDelete != null) {
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Rounded.Delete, contentDescription = stringResource(Res.string.action_delete),
                            tint = tokens.colors.textMuted, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun ShowBanner(episodes: List<DownloadItem>, onPlay: (DownloadItem) -> Unit) {
    val tokens = MaterialTheme.nuvio
    val first = episodes.firstOrNull() ?: return
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .height(232.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(tokens.colors.textPrimary.copy(alpha = 0.05f)),
    ) {
        (first.background ?: first.episodeThumbnail)?.let { art ->
            NuvioAsyncImage(model = art, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    0f to tokens.colors.background.copy(alpha = 0.96f),
                    0.55f to tokens.colors.background.copy(alpha = 0.72f),
                    1f to tokens.colors.background.copy(alpha = 0.15f),
                ),
            ),
        )
        Row(
            modifier = Modifier.align(Alignment.CenterStart).padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(width = 120.dp, height = 180.dp).clip(RoundedCornerShape(12.dp)).background(tokens.colors.textPrimary.copy(alpha = 0.08f))) {
                (first.poster ?: first.background)?.let { art ->
                    NuvioAsyncImage(model = art, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(first.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    text = listOfNotNull(
                        episodeCountLabel(episodes.size),
                        seasonsLabel(episodes),
                        formatDownloadBytes(episodes.sumOf { it.fileSize }),
                    ).joinToString("  ·  "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.colors.textSecondary,
                )
                Text(stringResource(Res.string.downloads_desktop_offline_hint), style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
                Spacer(Modifier.height(6.dp))
                episodes.firstOrNull { it.isPlayable }?.let { next ->
                    DownloadsPillButton(
                        text = next.episodeCode()?.let { stringResource(Res.string.action_play_episode, it) } ?: stringResource(Res.string.action_play),
                        icon = Icons.Rounded.PlayArrow,
                        onClick = { onPlay(next) },
                        emphasized = true,
                    )
                }
            }
        }
    }
}

@Composable
internal fun EpisodeRow(item: DownloadItem, selected: Boolean, onToggle: () -> Unit, onPlay: () -> Unit, onDelete: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val selectionLabel = stringResource(Res.string.downloads_select_item, item.rowTitle())
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val compact = maxWidth < CompactRowWidth
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                when {
                    selected -> tokens.colors.textPrimary.copy(alpha = 0.08f)
                    hovered -> tokens.colors.overlayHover
                    else -> tokens.colors.textPrimary.copy(alpha = 0.03f)
                },
            )
            .hoverable(interaction)
            .clickable(enabled = item.isPlayable, onClick = onPlay)
            .padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = selected,
            onCheckedChange = { onToggle() },
            modifier = Modifier.semantics { contentDescription = selectionLabel },
            colors = downloadsCheckboxColors(),
        )
        if (!compact) Thumbnail(item.episodeThumbnail ?: item.background ?: item.poster, Modifier.size(width = 160.dp, height = 90.dp)) {
            if (hovered && item.isPlayable) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(32.dp))
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.rowTitle(), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = listOfNotNull(item.episodeCode(), formatDownloadBytes(item.fileSize)).joinToString("  ·  "),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
            )
        }
        IconButton(onClick = onPlay, enabled = item.isPlayable) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(Res.string.action_play))
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Rounded.Delete, contentDescription = stringResource(Res.string.action_delete), tint = tokens.colors.textMuted)
        }
    }
    }
}
