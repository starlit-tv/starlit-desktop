package com.nuvio.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

@Composable
internal fun CalendarMonthPanel(
    month: YearMonth,
    selected: LocalDate,
    today: LocalDate,
    locale: Locale,
    days: Map<Long, List<CalendarEntry>>,
    canGoBack: Boolean,
    canGoForward: Boolean,
    onMonthChange: (YearMonth) -> Unit,
    onSelect: (LocalDate) -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    val firstWeekday = WeekFields.of(locale).firstDayOfWeek.value
    val grid = remember(month, firstWeekday) { calendarMonthGrid(month.atDay(1).toEpochDay(), firstWeekday) }
    Column(
        Modifier.fillMaxWidth().border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onMonthChange(month.minusMonths(1)) }, enabled = canGoBack) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(Res.string.action_previous))
            }
            Text(month.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale)),
                style = MaterialTheme.typography.titleLarge, color = colors.textPrimary,
                modifier = Modifier.weight(1f))
            TextButton(onClick = { onSelect(today) }) { Text(stringResource(Res.string.cw_airs_today_short)) }
            IconButton(onClick = { onMonthChange(month.plusMonths(1)) }, enabled = canGoForward) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(Res.string.action_next))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(7) { index ->
                val weekday = DayOfWeek.of((firstWeekday - 1 + index) % 7 + 1)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(weekday.getDisplayName(TextStyle.SHORT, locale), color = colors.textSecondary,
                        style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            grid.chunked(7).forEach { week ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    week.forEach { day ->
                        val date = LocalDate.ofEpochDay(day)
                        CalendarDayCell(
                            date, YearMonth.from(date) == month, date == selected, date == today,
                            days[day].orEmpty().size, locale, Modifier.weight(1f), onSelect,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarDayCell(
    date: LocalDate,
    inMonth: Boolean,
    selected: Boolean,
    today: Boolean,
    count: Int,
    locale: Locale,
    modifier: Modifier,
    onSelect: (LocalDate) -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val number = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    val shape = RoundedCornerShape(8.dp)
    val dayLabel = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
    val episodesLabel = stringResource(Res.string.compose_player_episodes)
    Column(
        modifier.height(58.dp).clip(shape)
            .background(if (selected) colors.accent.copy(alpha = 0.18f) else colors.surface)
            .border(if (selected || focused || today) 2.dp else 1.dp,
                if (selected || focused || today) colors.accent else colors.borderSubtle, shape)
            .selectable(selected = selected, enabled = inMonth, role = Role.Button,
                interactionSource = interaction, indication = null, onClick = { onSelect(date) })
            .semantics { contentDescription = "$dayLabel, $episodesLabel: ${number.format(count)}" }
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(number.format(date.dayOfMonth), color = if (inMonth) colors.textPrimary else colors.textMuted,
            style = MaterialTheme.typography.bodyMedium)
        if (count > 0) Text(number.format(count), color = colors.textPrimary,
            style = MaterialTheme.typography.labelSmall)
    }
}
