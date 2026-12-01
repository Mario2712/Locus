package io.github.mario2712.locus.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mario2712.locus.R
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/**
 * Kompakter Monatswähler: Jahr mit ‹ › blättern oder Jahreszahl antippen (→ Jahresraster), darunter 12 Monate.
 * Monate in [activeMonths] tragen einen Punkt (dort gibt es Einträge).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MonthPickerDialog(
    initial: YearMonth,
    latest: YearMonth,
    onDismiss: () -> Unit,
    onSelect: (YearMonth) -> Unit,
    activeMonths: Set<YearMonth> = emptySet(),
    daysPerYear: Map<Int, Int> = emptyMap(),
    earliestYear: Int = minOf(initial.year, daysPerYear.keys.minOrNull() ?: initial.year),
) {
    var year by remember { mutableStateOf(initial.year) }
    var pickYear by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = !pickYear, onClick = { year-- }) { Text("‹") }
                Text(
                    "$year ▾",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.clickable { pickYear = !pickYear }.padding(horizontal = 8.dp, vertical = 4.dp),
                )
                TextButton(enabled = !pickYear && year < latest.year, onClick = { year++ }) { Text("›") }
            }
        },
        text = {
            if (pickYear) {
                YearGrid(
                    years = (minOf(earliestYear, year)..latest.year).toList(),
                    selected = year,
                    daysPerYear = daysPerYear,
                    onlyWithData = false,
                    onSelect = { year = it; pickYear = false },
                )
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), maxItemsInEachRow = 3) {
                    (1..12).forEach { m ->
                        val month = YearMonth.of(year, m)
                        FilterChip(
                            selected = month == initial,
                            enabled = !month.isAfter(latest),
                            onClick = { onSelect(month) },
                            label = {
                                Text(month.month.getDisplayName(TextStyle.SHORT, io.github.mario2712.locus.ui.common.Format.locale) +
                                    if (month in activeMonths) " •" else "")
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * Jahresraster nach Jahrzehnten (4 je Zeile), neueste zuerst. Jahre mit Einträgen sind hervorgehoben und zeigen
 * die Zahl der erfassten Tage; mit [onlyWithData] sind Jahre ohne Einträge ausgeblendet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun YearGrid(
    years: List<Int>,
    selected: Int?,
    daysPerYear: Map<Int, Int>,
    onlyWithData: Boolean,
    onSelect: (Int) -> Unit,
) {
    val shown = years.filter { !onlyWithData || (daysPerYear[it] ?: 0) > 0 }.sortedDescending()
    Column(
        Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        shown.groupBy { it / 10 }.forEach { (decade, inDecade) ->
            Text("${decade * 10}er", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 4) {
                inDecade.forEach { y ->
                    val days = daysPerYear[y] ?: 0
                    FilterChip(
                        selected = y == selected,
                        onClick = { onSelect(y) },
                        label = {
                            Column {
                                Text(y.toString(), color = if (days > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                                if (days > 0) Text(stringResource(R.string.year_grid_days, days), style = MaterialTheme.typography.labelSmall)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat((4 - inDecade.size % 4) % 4) { androidx.compose.foundation.layout.Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Jahr wählen (Statistik): nur Jahre mit Einträgen. */
@Composable
fun YearPickerDialog(selected: Int?, daysPerYear: Map<Int, Int>, onDismiss: () -> Unit, onSelect: (Int) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.year_grid_title)) },
        text = { YearGrid(daysPerYear.keys.toList(), selected, daysPerYear, onlyWithData = true, onSelect = onSelect) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Erfasste Tage je Jahr und Monate mit Einträgen (aus aufgelösten Stationen und Besuchen, bis heute). */
object EntryCoverage {
    fun dates(
        resolved: List<io.github.mario2712.locus.domain.model.Stay>,
        visits: List<io.github.mario2712.locus.domain.model.Visit>,
        today: java.time.LocalDate,
    ): Set<java.time.LocalDate> {
        val out = HashSet<java.time.LocalDate>()
        resolved.filter { it.precision == io.github.mario2712.locus.domain.model.DatePrecision.DAY }.forEach { s ->
            var d = s.startDate
            val end = minOf(s.endDate, today)
            while (!d.isAfter(end)) { out += d; d = d.plusDays(1) }
        }
        visits.forEach { if (!it.date.isAfter(today)) out += it.date }
        return out
    }

    fun daysPerYear(dates: Set<java.time.LocalDate>): Map<Int, Int> = dates.groupingBy { it.year }.eachCount()
    fun months(dates: Set<java.time.LocalDate>): Set<YearMonth> = dates.mapTo(HashSet()) { YearMonth.from(it) }
}

