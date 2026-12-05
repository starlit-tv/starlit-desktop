package com.nuvio.app.features.calendar

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.home.MetaPreview

@Composable
internal fun CalendarEpisodeRow(entry: CalendarEntry, onShowDetails: (MetaPreview) -> Unit) {
    val colors = MaterialTheme.nuvio.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape)
            .border(if (focused) 2.dp else 1.dp, if (focused) colors.accent else colors.borderSubtle, shape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                onShowDetails(entry.target.preview)
            }.padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NuvioAsyncImage(entry.target.preview.poster, null,
            Modifier.size(width = 48.dp, height = 68.dp).clip(shape), contentScale = ContentScale.Crop)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(entry.target.preview.name, color = colors.textPrimary,
                style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val code = localizedSeasonEpisodeCode(entry.episode.season, entry.episode.episode).orEmpty()
            Text(listOfNotNull(code.takeIf { it.isNotBlank() }, entry.episode.title).joinToString(" · "),
                color = colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
