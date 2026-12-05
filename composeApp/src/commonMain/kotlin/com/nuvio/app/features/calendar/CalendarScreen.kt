package com.nuvio.app.features.calendar

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.nuvio.app.features.home.MetaPreview

@Composable
internal expect fun CalendarScreen(
    modifier: Modifier,
    topChromePadding: Dp?,
    onShowLibrary: () -> Unit,
    onShowWatchLater: () -> Unit,
    onShowDetails: (MetaPreview) -> Unit,
)
