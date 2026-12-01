package io.github.mario2712.locus.ui.data

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.mario2712.locus.R
import io.github.mario2712.locus.domain.reference.Defaults
import io.github.mario2712.locus.domain.stats.Gap
import io.github.mario2712.locus.domain.stats.Gaps
import io.github.mario2712.locus.ui.common.Format
import io.github.mario2712.locus.ui.common.TimelineCache
import io.github.mario2712.locus.ui.places.BackScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject

data class GapsState(val since: LocalDate, val gaps: List<Gap>)

@HiltViewModel
class GapsViewModel @Inject constructor(timelineCache: TimelineCache) : ViewModel() {
    val state: StateFlow<GapsState?> = timelineCache.snapshot.map { snap ->
        val since = snap.editor.defaults.documentedSince
        GapsState(since, Gaps.find(snap.resolved, snap.visits, Defaults.ME, since, snap.today))
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

/** Lückenfinder: alle Tage seit Erfassungsbeginn ohne Eintrag, nach Jahr gruppiert. */
@Composable
fun GapsScreen(onBack: () -> Unit, onOpenDay: (LocalDate) -> Unit, viewModel: GapsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackScaffold(stringResource(R.string.gaps_title), onBack) { modifier ->
        val s = state ?: return@BackScaffold
        val total = s.gaps.sumOf { it.days }
        val byYear = s.gaps.groupBy { it.from.year }
        var open by rememberSaveable(byYear.keys.firstOrNull()) { mutableStateOf(listOfNotNull(byYear.keys.firstOrNull())) }
        LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            item {
                Text(
                    if (total == 0) stringResource(R.string.gaps_none, Format.fullDate(s.since))
                    else pluralStringResource(R.plurals.gaps_summary, total, total, Format.fullDate(s.since)),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(R.string.gaps_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                )
            }
            byYear.forEach { (year, gaps) ->
                val expanded = year in open
                item(key = "y$year") {
                    Row(
                        Modifier.fillMaxWidth().clickable { open = if (expanded) open - year else open + year }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "$year · " + pluralStringResource(R.plurals.place_days, gaps.sumOf { it.days }, gaps.sumOf { it.days }),
                            style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f),
                        )
                        Text(if (expanded) "▾" else "▸", color = MaterialTheme.colorScheme.primary)
                    }
                    HorizontalDivider()
                }
                if (expanded) {
                    items(gaps, key = { "g${it.from}" }) { gap ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onOpenDay(gap.from) }.padding(vertical = 8.dp, horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                if (gap.days == 1) DAY.format(gap.from)
                                else "${DAY.format(gap.from)} – ${DAY.format(gap.to)}",
                            )
                            if (gap.days > 1) {
                                Text(
                                    pluralStringResource(R.plurals.place_days, gap.days, gap.days),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EE dd.MM.yyyy", Format.locale)
