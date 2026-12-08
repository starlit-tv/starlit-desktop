package com.nuvio.app.features.downloads

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/** Corner of every card on the desktop Downloads pages. */
internal val DownloadsCardShape = RoundedCornerShape(18.dp)

/** A quiet bordered panel; the desktop Downloads pages build everything out of these. */
@Composable
internal fun DownloadsCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(18.dp),
    highlighted: Boolean = false,
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(12.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = modifier
            .clip(DownloadsCardShape)
            .background(tokens.colors.textPrimary.copy(alpha = if (highlighted) 0.08f else 0.04f))
            .border(1.dp, if (highlighted) tokens.colors.accent.copy(alpha = 0.5f) else tokens.colors.borderSubtle, DownloadsCardShape)
            .padding(padding),
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

/** How a download reads at a glance; each state has one colour across the page. */
internal enum class DownloadVisualState { Downloading, Starting, Queued, Paused, Failed, Ready, Verifying }

internal val DownloadItem.isQueued: Boolean get() = status == DownloadStatus.Downloading && phase == "Queued"

internal val DownloadItem.isTorrent: Boolean get() = torrentHash != null && sourceUrl.isBlank()

internal fun DownloadItem.visualState(): DownloadVisualState = when (status) {
    DownloadStatus.Downloading -> when {
        isQueued -> DownloadVisualState.Queued
        phase == "Finding source" || phase == "Connecting" -> DownloadVisualState.Starting
        else -> DownloadVisualState.Downloading
    }
    DownloadStatus.Paused -> DownloadVisualState.Paused
    DownloadStatus.Failed -> DownloadVisualState.Failed
    DownloadStatus.Completed -> if (isPlayable) DownloadVisualState.Ready else DownloadVisualState.Verifying
}

@Composable
internal fun DownloadVisualState.color(): Color {
    val colors = MaterialTheme.nuvio.colors
    return when (this) {
        DownloadVisualState.Downloading -> colors.accent
        DownloadVisualState.Starting, DownloadVisualState.Queued, DownloadVisualState.Verifying -> colors.textSecondary
        DownloadVisualState.Paused -> colors.warning
        DownloadVisualState.Failed -> colors.danger
        DownloadVisualState.Ready -> colors.success
    }
}

@Composable
internal fun DownloadVisualState.label(item: DownloadItem): String = when (this) {
    DownloadVisualState.Downloading -> stringResource(Res.string.downloads_desktop_downloading)
    DownloadVisualState.Starting -> startingPhaseLabel(item)
    DownloadVisualState.Queued -> stringResource(Res.string.downloads_desktop_queued)
    DownloadVisualState.Paused -> stringResource(Res.string.downloads_mobile_paused)
    DownloadVisualState.Failed -> stringResource(Res.string.downloads_status_failed)
    DownloadVisualState.Ready -> stringResource(Res.string.downloads_mobile_ready)
    DownloadVisualState.Verifying -> stringResource(Res.string.downloads_desktop_verifying)
}

/** A small coloured status label with a dot. */
@Composable
internal fun DownloadStatusPill(item: DownloadItem) {
    val state = item.visualState()
    val color = state.color()
    Row(
        modifier = Modifier.clip(CircleShape).background(color.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Text(state.label(item), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
    }
}

/** A compact fact about a transfer, such as its speed or seed count. */
@Composable
internal fun DownloadFactChip(text: String, icon: ImageVector? = null, tint: Color? = null) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(tokens.colors.textPrimary.copy(alpha = 0.06f))
            .padding(horizontal = 9.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, contentDescription = null, tint = tint ?: tokens.colors.textSecondary, modifier = Modifier.size(14.dp)) }
        Text(text, style = MaterialTheme.typography.labelMedium, color = tokens.colors.textSecondary, maxLines = 1)
    }
}

/** A thick rounded progress bar filled to [progress] in [color]. */
@Composable
internal fun DownloadsProgressTrack(progress: Float, color: Color, modifier: Modifier = Modifier, height: Dp = 8.dp) {
    val tokens = MaterialTheme.nuvio
    Box(modifier.height(height).clip(CircleShape).background(tokens.colors.textPrimary.copy(alpha = 0.10f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).clip(CircleShape).background(color))
    }
}

/** A rounded action button for the desktop Downloads pages; [emphasized] fills it with the accent colour. */
@Composable
internal fun DownloadsPillButton(
    text: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    enabled: Boolean = true,
    emphasized: Boolean = false,
    destructive: Boolean = false,
) {
    val tokens = MaterialTheme.nuvio
    val container = when {
        emphasized -> tokens.colors.accent
        destructive -> tokens.colors.danger.copy(alpha = 0.12f)
        else -> tokens.colors.textPrimary.copy(alpha = 0.08f)
    }
    val content = when {
        emphasized -> tokens.colors.onAccent
        destructive -> tokens.colors.danger
        else -> tokens.colors.textPrimary
    }
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (enabled) container else container.copy(alpha = container.alpha * 0.4f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(PaddingValues(start = if (icon != null) 14.dp else 18.dp, end = 18.dp, top = 10.dp, bottom = 10.dp)),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (enabled) content else content.copy(alpha = 0.45f)
        icon?.let { Icon(it, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp)) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1)
    }
}

/** A square icon-only action with a soft background. */
@Composable
internal fun DownloadsIconButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, enabled: Boolean = true, tint: Color? = null) {
    val tokens = MaterialTheme.nuvio
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(tokens.colors.textPrimary.copy(alpha = 0.07f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = (tint ?: tokens.colors.textPrimary).copy(alpha = if (enabled) 1f else 0.4f),
            modifier = Modifier.size(20.dp))
    }
}

/** A segmented 1–5 choice for simultaneous downloads; lowering it lets transfers already running finish. */
@Composable
internal fun ParallelDownloadsPicker(value: Int, onSelect: (Int) -> Unit, compact: Boolean = false) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier.clip(CircleShape).background(tokens.colors.textPrimary.copy(alpha = 0.08f)).padding(3.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ParallelDownloadChoices.forEach { count ->
            val selected = count == value
            val optionDescription = stringResource(Res.string.downloads_mobile_parallel, count)
            Box(
                modifier = Modifier
                    .size(width = if (compact) 32.dp else 40.dp, height = if (compact) 28.dp else 32.dp)
                    .clip(CircleShape)
                    .background(if (selected) tokens.colors.accent else Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(count) })
                    .semantics { contentDescription = optionDescription },
                contentAlignment = Alignment.Center,
            ) {
                Text("$count", style = MaterialTheme.typography.labelLarge,
                    color = if (selected) tokens.colors.onAccent else tokens.colors.textPrimary)
            }
        }
    }
}

/** Bumped on every change, so the queue header and the settings dialog show the same choice. */
private val parallelRevision = mutableIntStateOf(0)

/** The simultaneous-downloads picker wired to the saved preference. */
@Composable
internal fun ParallelDownloadsControl(compact: Boolean = false) {
    val revision = parallelRevision.intValue
    val parallel = remember(revision) { DownloadDesktopFeatures.parallelDownloads() }
    ParallelDownloadsPicker(parallel, compact = compact, onSelect = { count ->
        DownloadDesktopFeatures.setParallelDownloads(count)
        parallelRevision.intValue = revision + 1
    })
}

/**
 * A line chart of recent speeds, newest on the right. Each series is drawn against the same scale,
 * so download and upload compare honestly. [capacity] samples span the full width.
 */
@Composable
internal fun SpeedChart(
    series: List<Pair<List<Long>, Color>>,
    capacity: Int,
    modifier: Modifier = Modifier,
    fillFirst: Boolean = true,
    gridLines: Int = 0,
) {
    val grid = MaterialTheme.nuvio.colors.textPrimary.copy(alpha = 0.06f)
    Canvas(modifier) {
        val ceiling = series.maxOfOrNull { (values, _) -> values.maxOrNull() ?: 0L }?.coerceAtLeast(1L)?.toFloat() ?: 1f
        val step = size.width / (capacity - 1).coerceAtLeast(1)
        for (line in 1..gridLines) {
            val y = size.height * line / (gridLines + 1)
            drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        }
        series.forEachIndexed { index, (values, color) ->
            if (values.size < 2) return@forEachIndexed
            val start = size.width - step * (values.size - 1)
            fun point(i: Int) = Offset(start + step * i, size.height - (values[i] / ceiling) * size.height * 0.92f)
            val line = Path().apply {
                moveTo(point(0).x, point(0).y)
                for (i in 1 until values.size) lineTo(point(i).x, point(i).y)
            }
            if (index == 0 && fillFirst) {
                val area = Path().apply {
                    moveTo(start, size.height)
                    for (i in values.indices) lineTo(point(i).x, point(i).y)
                    lineTo(point(values.lastIndex).x, size.height)
                    close()
                }
                drawPath(area, color.copy(alpha = 0.14f))
            }
            drawPath(line, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** A labelled figure in a card: label, large value and an optional caption and footer. */
@Composable
internal fun DownloadsStatTile(
    label: String,
    value: String,
    caption: String?,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    DownloadsCard(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = tokens.colors.textMuted, modifier = Modifier.size(16.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = tokens.colors.textSecondary, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
            color = valueColor ?: tokens.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        footer?.invoke()
        caption?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A section title with an optional muted detail and trailing controls. */
@Composable
internal fun DownloadsSectionHeader(title: String, detail: String?, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 18.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (!detail.isNullOrBlank()) {
            Text(detail, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textMuted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            Box(Modifier.weight(1f))
        }
        trailing?.invoke()
    }
}

internal fun formatDownloadRate(bytesPerSecond: Long): String = "${formatDownloadBytes(bytesPerSecond)}/s"
