package com.nuvio.app.features.calendar

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioSegment
import com.nuvio.app.core.ui.NuvioSegmentedControl
import com.nuvio.app.core.ui.desktopPageHorizontalPaddingForWidth
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.watchlater.LibraryView
import com.nuvio.app.features.watchlater.LibraryViewSwitcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private enum class CalendarView { Month, Agenda }

@Composable
internal actual fun CalendarScreen(
    modifier: Modifier,
    topChromePadding: Dp?,
    onShowLibrary: () -> Unit,
    onShowWatchLater: () -> Unit,
    onShowDetails: (MetaPreview) -> Unit,
) {
    val profile by ProfileRepository.state.collectAsState()
    val library by LibraryRepository.uiState.collectAsState()
    val auth by AuthRepository.state.collectAsState()
    val account = (auth as? AuthState.Authenticated)?.userId
    val profileId = profile.activeProfile?.profileIndex ?: ProfileRepository.activeProfileId
    val kids = profile.activeProfile?.kidsContentFilterEnabled == true
    val active = LocalScreenActive.current
    LaunchedEffect(active, profileId) {
        if (active) LibraryRepository.ensureLoaded()
    }
    val ready = auth !is AuthState.Loading && library.profileId == profileId && library.isLoaded
    val targets = remember(library, ready, profileId, kids) {
        if (ready) scopedCalendarTargets(library, profileId, kids) else emptyList()
    }
    val state = remember(account, auth is AuthState.Loading, profileId, library.profileGeneration, library.sourceMode, kids) {
        CalendarScreenState()
    }
    LaunchedEffect(active, ready, targets, state, state.refreshRequest) {
        while (active && ready) {
            state.refresh(targets, kids, profileId)
            delay(30 * 60_000L)
        }
    }
    var today by remember { mutableStateOf(LocalDate.now()) }
    LaunchedEffect(active) {
        while (active) {
            today = LocalDate.now()
            delay(60_000L)
        }
    }
    val language by ThemeSettingsRepository.selectedAppLanguage.collectAsState()
    val locale = remember(language) { Locale.getDefault() }
    val targetIds = targets.mapTo(hashSetOf()) { it.id }
    val snapshot = state.snapshot.retain(targetIds)
    val days = remember(snapshot.series, today) {
        buildCalendarDays(
            snapshot.series.values.toList(),
            YearMonth.from(today).minusMonths(1).atDay(1).toEpochDay(),
            today.plusDays(CALENDAR_FUTURE_DAYS).toEpochDay(),
        )
    }
    val libraryFailed = library.profileId == profileId && library.errorMessage != null
    val loading = !ready && !libraryFailed || state.isRefreshing ||
        targets.any { it.id !in snapshot.series && it.id !in snapshot.failures }
    val failed = libraryFailed || snapshot.failures.isNotEmpty()
    val scope = rememberCoroutineScope()
    CalendarContent(
        modifier, topChromePadding, today, locale, days, loading, failed,
        onRefresh = {
            state.requestRefresh()
            if (!ready || libraryFailed) scope.launch {
                LibraryRepository.pullFromServer(profileId, TrackingRefreshIntent.USER_INITIATED)
            }
        },
        onShowLibrary = onShowLibrary, onShowWatchLater = onShowWatchLater,
        onShowDetails = onShowDetails,
    )
}

@Composable
private fun CalendarContent(
    modifier: Modifier,
    topChromePadding: Dp?,
    today: LocalDate,
    locale: Locale,
    days: Map<Long, List<CalendarEntry>>,
    loading: Boolean,
    failed: Boolean,
    onRefresh: () -> Unit,
    onShowLibrary: () -> Unit,
    onShowWatchLater: () -> Unit,
    onShowDetails: (MetaPreview) -> Unit,
) {
    var view by remember { mutableStateOf(CalendarView.Month) }
    var month by remember { mutableStateOf(YearMonth.from(today)) }
    var selected by remember { mutableStateOf(today) }
    val firstMonth = YearMonth.from(today).minusMonths(1)
    val lastMonth = YearMonth.from(today.plusDays(CALENDAR_FUTURE_DAYS))
    val colors = MaterialTheme.nuvio.colors
    BoxWithConstraints(modifier.fillMaxSize()) {
        val pageInset = desktopPageHorizontalPaddingForWidth(maxWidth.value)
        Column(Modifier.fillMaxSize()) {
            NuvioScreenHeader(
                title = stringResource(Res.string.library_title),
                modifier = Modifier.padding(horizontal = pageInset),
                topPadding = topChromePadding,
            )
            Row(Modifier.padding(horizontal = pageInset)) {
                LibraryViewSwitcher(LibraryView.Calendar, onSelect = {
                    when (it) {
                        LibraryView.Library -> onShowLibrary()
                        LibraryView.WatchLater -> onShowWatchLater()
                        LibraryView.Calendar -> Unit
                    }
                })
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = pageInset, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(Res.string.calendar_title), style = MaterialTheme.typography.headlineSmall,
                            color = colors.textPrimary, modifier = Modifier.weight(1f))
                        TextButton(onClick = onRefresh, enabled = !loading || failed) {
                            Text(stringResource(if (failed) Res.string.action_retry else Res.string.action_refresh))
                        }
                    }
                    Text(stringResource(Res.string.calendar_description), color = colors.textSecondary,
                        style = MaterialTheme.typography.bodyMedium)
                }
                item {
                    NuvioSegmentedControl(
                        segments = listOf(
                            NuvioSegment(CalendarView.Month, stringResource(Res.string.calendar_month)),
                            NuvioSegment(CalendarView.Agenda, stringResource(Res.string.calendar_agenda)),
                        ),
                        selected = view,
                        onSelect = { view = it },
                    )
                }
                if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (failed) item {
                    Text(stringResource(if (days.isEmpty()) Res.string.calendar_load_failed else Res.string.calendar_partial),
                        color = colors.textSecondary)
                }
                if (view == CalendarView.Month) {
                    item {
                        CalendarMonthPanel(
                            month = month, selected = selected, today = today, locale = locale, days = days,
                            canGoBack = month > firstMonth, canGoForward = month < lastMonth,
                            onMonthChange = { next ->
                                month = next
                                selected = if (YearMonth.from(today) == next) today else next.atDay(1)
                            },
                            onSelect = { date -> selected = date; month = YearMonth.from(date) },
                        )
                    }
                    item { CalendarDateHeading(selected, locale) }
                    val entries = days[selected.toEpochDay()].orEmpty()
                    if (entries.isEmpty() && !loading && (!failed || days.isNotEmpty())) item {
                        Text(stringResource(if (days.isEmpty()) Res.string.calendar_empty else Res.string.calendar_empty_day),
                            color = colors.textSecondary)
                    }
                    items(entries, key = { it.key }) { CalendarEpisodeRow(it, onShowDetails) }
                } else {
                    val agenda = days.filterKeys { it >= today.minusDays(CALENDAR_AGENDA_PAST_DAYS).toEpochDay() }
                    if (agenda.isEmpty() && !loading && !failed) item {
                        Text(stringResource(Res.string.calendar_empty), color = colors.textSecondary)
                    }
                    agenda.forEach { (day, entries) ->
                        item(key = "day:$day") { CalendarDateHeading(LocalDate.ofEpochDay(day), locale) }
                        items(entries, key = { it.key }) { CalendarEpisodeRow(it, onShowDetails) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarDateHeading(date: LocalDate, locale: Locale) {
    Text(
        date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.nuvio.colors.textPrimary,
    )
}
