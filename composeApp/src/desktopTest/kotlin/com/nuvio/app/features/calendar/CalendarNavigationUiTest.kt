package com.nuvio.app.features.calendar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.home.MetaPreview
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

class CalendarNavigationUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun dayAndEpisodeActivateTheirIntendedTargets() {
        val today = LocalDate.of(2026, 12, 5)
        val date = today.plusDays(1)
        val target = CalendarTarget(MetaPreview("test-series", "series", "Example Show"))
        val entry = CalendarEntry(target, CalendarEpisode("test-episode", 1, 2, "Example Episode", "2026-12-06"), date.toEpochDay(), 0)
        var selected: LocalDate? = null
        var opened: MetaPreview? = null
        compose.setContent {
            NuvioTheme {
                Column(Modifier.size(900.dp, 650.dp)) {
                    CalendarMonthPanel(YearMonth.from(today), today, today, Locale.US,
                        mapOf(date.toEpochDay() to listOf(entry)), true, true, {}, { selected = it })
                    CalendarEpisodeRow(entry) { opened = it }
                }
            }
        }
        val dateLabel = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(Locale.US))
        compose.onNodeWithContentDescription(dateLabel, substring = true).performClick()
        compose.onNodeWithText("Example Show", substring = false).performClick()
        compose.runOnIdle {
            assertEquals(date, selected)
            assertEquals(target.preview, opened)
        }
    }
}
