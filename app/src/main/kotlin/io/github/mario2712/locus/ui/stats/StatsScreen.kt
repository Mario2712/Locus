package io.github.mario2712.locus.ui.stats

import androidx.compose.foundation.background
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import io.github.mario2712.locus.domain.stats.WorkFilter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.mario2712.locus.R
import io.github.mario2712.locus.domain.reference.Defaults
import io.github.mario2712.locus.domain.reference.ReferenceData
import io.github.mario2712.locus.domain.repository.StayRepository
import io.github.mario2712.locus.domain.repository.VisitRepository
import io.github.mario2712.locus.domain.stats.YearStats
import io.github.mario2712.locus.domain.stats.YearStatsData
import io.github.mario2712.locus.ui.common.EditorCatalog
import io.github.mario2712.locus.ui.common.EditorData
import io.github.mario2712.locus.ui.common.Format
import io.github.mario2712.locus.ui.common.SectionCard
import io.github.mario2712.locus.ui.common.TypeDot
import io.github.mario2712.locus.ui.common.MonthPickerDialog
import io.github.mario2712.locus.ui.common.themedColor
import io.github.mario2712.locus.ui.editor.DatePickerDialogFor
import io.github.mario2712.locus.ui.places.BackScaffold
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt
import androidx.compose.ui.text.drawText
import javax.inject.Inject

/** Gewählter Zeitraum der Statistik. */
sealed interface StatsPeriod {
    data class Year(val year: Int) : StatsPeriod
    data class Month(val month: YearMonth) : StatsPeriod
    data object Last30 : StatsPeriod

    /** Gesamter Zeitraum ab dem ersten Eintrag. */
    data object All : StatsPeriod
    data class Custom(val from: LocalDate, val to: LocalDate) : StatsPeriod
}

/** Jahrestage für den Reiter „Besonderes“. */
data class SpecialStats(
    val birthdays: List<Pair<String, List<io.github.mario2712.locus.domain.stats.DayWhere>>> = emptyList(),
    val newYearsEve: List<io.github.mario2712.locus.domain.stats.DayWhere> = emptyList(),
    val christmas: List<io.github.mario2712.locus.domain.stats.DayWhere> = emptyList(),
    val firstVisitAges: List<io.github.mario2712.locus.domain.stats.FirstVisitAge> = emptyList(),
    val hasBirthDate: Boolean = false,
)

/** Wessen Statistik: ich, die zweite Person oder nur gemeinsame Einträge. */
enum class StatsPerson { ME, PARTNER, TOGETHER }

data class StatsUiState(
    val period: StatsPeriod,
    val person: StatsPerson = StatsPerson.ME,
    /** Gleich langer Zeitraum davor (Vorjahr bis zum selben Tag, Vormonat …) für ▲/▼. */
    val previous: YearStatsData? = null,
    val special: SpecialStats = SpecialStats(),
    /** Nur bei „Gesamt“: Weltabdeckung, treue und wiederentdeckte Orte. */
    val coverage: io.github.mario2712.locus.domain.stats.WorldCoverage? = null,
    val loyal: List<io.github.mario2712.locus.domain.stats.LoyalPlace> = emptyList(),
    val rediscovered: List<io.github.mario2712.locus.domain.stats.Rediscovered> = emptyList(),
    /** Nur bei „Gesamt“: Kennzahlen je Jahr, neuestes zuerst. */
    val perYear: List<Pair<Int, YearStatsData>> = emptyList(),
    /** Alles vor dem Erfassungsbeginn (nur nachgetragene, unvollständige Einträge). */
    val beforeDocumented: YearStatsData? = null,
    val years: List<Int> = emptyList(),
    val daysPerYear: Map<Int, Int> = emptyMap(),
    val activeMonths: Set<YearMonth> = emptySet(),
    val stats: YearStatsData? = null,
    val editor: EditorData = EditorData(),
    val workFilter: WorkFilter = WorkFilter.ALL,
)

@HiltViewModel
class StatsViewModel @Inject constructor(
    clock: Clock,
    stays: StayRepository,
    visits: VisitRepository,
    editorCatalog: EditorCatalog,
    timelineCache: io.github.mario2712.locus.ui.common.TimelineCache,
) : ViewModel() {
    // Zwischenspeicher der Berechnung (nur im Rechen-Thread der Statistik benutzt)
    private var memoKey: Any? = null
    private var memoCtx: io.github.mario2712.locus.domain.stats.StatsContext? = null
    private val memoResults = HashMap<Triple<LocalDate, LocalDate, Boolean>, YearStatsData>()

    val today: LocalDate = LocalDate.now(clock)
    private val period = MutableStateFlow<StatsPeriod>(StatsPeriod.Year(today.year))
    private val workFilter = MutableStateFlow(WorkFilter.ALL)
    private val person = MutableStateFlow(StatsPerson.ME)
    private val options = combine(workFilter, person) { w, who -> w to who }
    /** Sichtbarer Reiter: Teile, die nur ein anderer Reiter braucht, werden nicht berechnet. */
    private val tab = MutableStateFlow(0)

    val state: StateFlow<StatsUiState> = combine(
        timelineCache.snapshot, period, options, tab,
    ) { snap, p, (wf, who), visibleTab ->
        val allStays = snap.stays
        val allVisits = snap.visits
        val editor = snap.editor
        val me = Defaults.ME
        val partner = editor.persons.firstOrNull { !it.isMe }?.id
        // Gemeinsam: nur Einträge, bei denen beide dabei waren (aus meiner Sicht gerechnet).
        val (s, v, subject) = when {
            who == StatsPerson.PARTNER && partner != null -> Triple(allStays, allVisits, partner)
            who == StatsPerson.TOGETHER && partner != null -> Triple(
                allStays.filter { me in it.participants && partner in it.participants },
                allVisits.filter { me in it.participants && partner in it.participants },
                me,
            )
            else -> Triple(allStays, allVisits, me)
        }
        val years = ((s.map { it.startDate.year } + v.map { it.date.year }) + today.year).filter { it > 1 }.distinct().sortedDescending()
        val (from, to) = when (p) {
            is StatsPeriod.Year -> LocalDate.of(p.year, 1, 1) to LocalDate.of(p.year, 12, 31)
            is StatsPeriod.Month -> p.month.atDay(1) to p.month.atEndOfMonth()
            StatsPeriod.Last30 -> today.minusDays(29) to today
            is StatsPeriod.Custom -> p.from to p.to
            StatsPeriod.All -> {
                val first = (s.filter { it.precision != io.github.mario2712.locus.domain.model.DatePrecision.UNKNOWN }.map { it.startDate } +
                    v.filter { it.precision != io.github.mario2712.locus.domain.model.DatePrecision.UNKNOWN }.map { it.date }).minOrNull()
                (first ?: today) to today
            }
        }
        // Gesamtdaten einmal vorbereiten und für Zeitraum, Vorzeitraum und alle Jahre wiederverwenden;
        // bei gleichem Datenstand (z. B. Reiterwechsel) auch die fertigen Ergebnisse.
        val key = Triple(snap, who, wf)
        if (key != memoKey) {
            memoKey = key
            memoCtx = YearStats.context(
                subject, s, v, editor.placesById, editor.typesById, editor.categoriesById, editor.homebases, today, wf,
                preResolved = if (who == StatsPerson.TOGETHER) null else snap.resolved,
            )
            memoResults.clear()
        }
        val ctx = memoCtx!!
        fun compute(a: LocalDate, b: LocalDate, allTime: Boolean = false) = memoResults.getOrPut(Triple(a, b, allTime)) {
            YearStats.compute(
                a, b, subject, s, v, editor.placesById, editor.typesById, editor.categoriesById, editor.rank, editor.homebases, today, wf, allTime,
                context = ctx,
            )
        }
        val stats = compute(from, to, allTime = p == StatsPeriod.All)
        // Nur berechnen, was der sichtbare Reiter zeigt (0 Überblick, 1 Besuche, 4 Rekorde, 5 Besonderes).
        val perYear = if (p == StatsPeriod.All && (visibleTab == 0 || visibleTab == 4)) {
            // Nur vollständig erfasste Jahre (ab Erfassungsbeginn); alles davor steht gesammelt in einer Zeile.
            (today.year downTo maxOf(from.year, editor.defaults.documentedSinceYear))
                .map { y -> y to compute(LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31)) }
        } else {
            emptyList()
        }
        // Vorzeitraum gleicher Länge; läuft der Zeitraum noch, nur bis zum selben Tag.
        val effectiveTo = minOf(to, today)
        val (prevFrom, prevTo) = when (p) {
            is StatsPeriod.Year -> from.minusYears(1) to effectiveTo.minusYears(1)
            is StatsPeriod.Month -> from.minusMonths(1) to effectiveTo.minusMonths(1)
            else -> {
                val length = java.time.temporal.ChronoUnit.DAYS.between(from, effectiveTo) + 1
                from.minusDays(length) to from.minusDays(1)
            }
        }
        val firstEntry = (allStays.map { it.startDate } + allVisits.map { it.date }).minOrNull()
        val previous = if (visibleTab == 0 && p != StatsPeriod.All && firstEntry != null && !prevTo.isBefore(firstEntry)) compute(prevFrom, prevTo) else null
        // Jahrestage (unabhängig vom Zeitraum, über alle Jahre)
        val resolvedAll = snap.resolved
        val subjectPerson = editor.persons.firstOrNull { it.id == subject }
        fun annual(day: java.time.MonthDay, personId: io.github.mario2712.locus.domain.model.PersonId) =
            io.github.mario2712.locus.domain.stats.SpecialDays.annual(day, personId, resolvedAll, allVisits, editor.placesById, editor.homebases, editor.rank, today)
        val homeCountries = editor.homebases.placeIds.mapNotNull { id -> editor.placesById[id]?.let { ReferenceData.countableCountry(it.countryIso2)?.iso2 } }.toSet()
        val all = p == StatsPeriod.All
        val needCountries = visibleTab == 5 || (all && visibleTab == 0)
        val countryStats = if (!needCountries) emptyList() else io.github.mario2712.locus.domain.countrypoints.CountryPointsCalculator()
            .calculate(resolvedAll, allVisits, editor.placesById, editor.typesById, editor.categoriesById).byPerson[subject].orEmpty().values
        val special = if (visibleTab != 5) SpecialStats() else SpecialStats(
            birthdays = editor.persons.mapNotNull { person ->
                person.birthDate?.let { b -> person.name to annual(java.time.MonthDay.from(b), person.id).filter { !it.date.isBefore(b) } }
            },
            newYearsEve = annual(java.time.MonthDay.of(12, 31), subject),
            christmas = annual(java.time.MonthDay.of(12, 24), subject),
            firstVisitAges = subjectPerson?.birthDate?.let { io.github.mario2712.locus.domain.stats.SpecialDays.firstVisitAges(it, countryStats, homeCountries) }.orEmpty(),
            hasBirthDate = subjectPerson?.birthDate != null,
        )
        val lt = io.github.mario2712.locus.domain.stats.LongTermStats
        StatsUiState(
            p, who, previous, special,
            coverage = if (all && visibleTab == 0) lt.worldCoverage(countryStats) else null,
            loyal = if (all && visibleTab == 1) lt.loyalPlaces(subject, v, editor.placesById, editor.homebases) else emptyList(),
            rediscovered = if (all && visibleTab == 1) lt.rediscovered(subject, if (who == StatsPerson.TOGETHER) io.github.mario2712.locus.domain.timeline.Timeline.resolve(s, editor.homebases, today) else resolvedAll, v, editor.placesById, editor.homebases) else emptyList(),
            perYear = perYear, years = years,
            beforeDocumented = beforeDocumented(perYear.isNotEmpty(), from, editor.defaults.documentedSince, countryStats, homeCountries, ::compute), daysPerYear = snap.daysPerYear, activeMonths = snap.activeMonths, stats = stats, editor = editor, workFilter = wf,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(60_000), StatsUiState(StatsPeriod.Year(today.year)))

    /** Sammelzeile „vor Erfassungsbeginn“: datierte frühere Einträge plus Länder ohne Datum. */
    private fun beforeDocumented(
        show: Boolean,
        from: LocalDate,
        documentedSince: LocalDate,
        countryStats: Collection<io.github.mario2712.locus.domain.countrypoints.CountryStats>,
        homeCountries: Set<String>,
        compute: (LocalDate, LocalDate, Boolean) -> YearStatsData,
    ): YearStatsData? {
        if (!show) return null
        val undated = countryStats.filter { !it.dateKnown }.map { it.countryIso2 }
        if (from >= documentedSince && undated.isEmpty()) return null
        val base = compute(minOf(from, documentedSince.minusDays(1)), documentedSince.minusDays(1), false)
        val countries = (base.countries + undated).distinct()
        if (countries.isEmpty()) return null
        return base.copy(countries = countries, newCountries = countries.filter { it !in homeCountries })
    }

    fun select(value: StatsPeriod) {
        period.value = value
    }

    fun setPerson(value: StatsPerson) {
        person.value = value
    }

    fun setTab(value: Int) {
        tab.value = value
    }

    fun setWorkFilter(value: WorkFilter) {
        workFilter.value = value
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    onBack: () -> Unit,
    onOpenDay: (LocalDate) -> Unit,
    onOpenPlace: (String) -> Unit = {},
    onOpenReview: (Int) -> Unit = {},
    viewModel: StatsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(tab) { viewModel.setTab(tab) }
    val tabs = listOf(
        R.string.stats_tab_overview, R.string.stats_tab_visits, R.string.stats_tab_travel, R.string.stats_tab_work,
        R.string.stats_tab_records, R.string.stats_tab_special,
    )
    BackScaffold(stringResource(R.string.stats_title), onBack) { modifier ->
        Column(
            modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PeriodSelector(state, viewModel)
            PersonRow(state, viewModel::setPerson)
            WorkFilterRow(state.workFilter, viewModel::setWorkFilter)
            PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
                tabs.forEachIndexed { index, label ->
                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(stringResource(label)) })
                }
            }
            val stats = state.stats ?: return@Column
            when (tab) {
                0 -> {
                    val reviewYear = (state.period as? StatsPeriod.Year)?.year ?: viewModel.today.year
                    androidx.compose.material3.OutlinedButton(onClick = { onOpenReview(reviewYear) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.review_open, reviewYear))
                    }
                    OverviewTab(state, stats, onOpenDay)
                }
                1 -> VisitsTab(stats, state.editor, onOpenPlace, state)
                2 -> TravelTab(stats, state.editor)
                3 -> WorkTab(stats, state.editor)
                4 -> RecordsTab(stats, state.editor, onOpenPlace, state.perYear)
                else -> SpecialTab(state.special, state.editor, onOpenDay)
            }
        }
    }
}

@Composable
private fun PersonRow(state: StatsUiState, onChange: (StatsPerson) -> Unit) {
    val partner = state.editor.persons.firstOrNull { !it.isMe } ?: return
    val me = state.editor.persons.firstOrNull { it.isMe }?.name ?: stringResource(R.string.stats_person_me)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(state.person == StatsPerson.ME, { onChange(StatsPerson.ME) }, label = { Text(me) })
        FilterChip(state.person == StatsPerson.PARTNER, { onChange(StatsPerson.PARTNER) }, label = { Text(partner.name) })
        FilterChip(state.person == StatsPerson.TOGETHER, { onChange(StatsPerson.TOGETHER) }, label = { Text(stringResource(R.string.stats_person_together)) })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverviewTab(state: StatsUiState, stats: YearStatsData, onOpenDay: (LocalDate) -> Unit) {
    val editor = state.editor
    val prev = state.previous
    SectionCard(periodLabel(state.period)) {
        val coverage = state.coverage
        if (coverage != null) {
            // Gesamt: Weltabdeckung statt „neu“
            FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile("${coverage.countries} / ${coverage.ofCountries}", stringResource(R.string.stats_world_share, coverage.countries * 100 / coverage.ofCountries))
                StatTile("${coverage.continents.size} / ${io.github.mario2712.locus.domain.model.Continent.entries.size}", stringResource(R.string.stats_continents))
                StatTile(stats.citiesVisited.toString(), stringResource(R.string.stats_cities_total))
                StatTile(stats.trips.toString(), stringResource(R.string.stats_trips))
                StatTile(stats.nightsAway.toString(), stringResource(R.string.stats_nights_away))
                StatTile(stats.recordedDays.toString(), stringResource(R.string.stats_recorded_days))
            }
            Text(coverage.continents.joinToString(" · ") { it.nameDe }, style = MaterialTheme.typography.bodySmall)
            if (coverage.undated > 0) {
                Text(stringResource(R.string.stats_undated_countries, coverage.undated), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (stats.countries.isNotEmpty()) {
                Text(stats.countries.mapNotNull { ReferenceData.country(it)?.flag }.joinToString(" "), style = MaterialTheme.typography.titleLarge)
            }
            return@SectionCard
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(stats.recordedDays.toString(), stringResource(R.string.stats_recorded_days), prev?.let { stats.recordedDays - it.recordedDays })
            StatTile(stats.countries.size.toString(), stringResource(R.string.stats_countries), prev?.let { stats.countries.size - it.countries.size })
            StatTile(stats.newCountries.size.toString(), stringResource(R.string.stats_new_countries), prev?.let { stats.newCountries.size - it.newCountries.size })
            StatTile(stats.newCities.size.toString(), stringResource(R.string.stats_new_cities), prev?.let { stats.newCities.size - it.newCities.size })
            StatTile(stats.trips.toString(), stringResource(R.string.stats_trips), prev?.let { stats.trips - it.trips })
            StatTile(stats.nightsAway.toString(), stringResource(R.string.stats_nights_away), prev?.let { stats.nightsAway - it.nightsAway })
        }
        if (prev != null) {
            Text(stringResource(R.string.stats_compare_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (stats.countries.isNotEmpty()) {
            Text(stats.countries.mapNotNull { ReferenceData.country(it)?.flag }.joinToString(" "), style = MaterialTheme.typography.titleLarge)
        }
        if (stats.newCountries.isNotEmpty()) {
            Text(
                stringResource(R.string.stats_new_countries_list, stats.newCountries.mapNotNull { ReferenceData.country(it) }.joinToString(", ") { "${it.flag} ${it.nameDe}" }),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    // Tage nach Art: Hauptart (jeder Tag einmal) oder alle Arten (geteilte Tage mehrfach)
    var allTypes by rememberSaveable { mutableStateOf(false) }
    val byType = if (allTypes) stats.daysWithType else stats.daysByMainType
    if (byType.isNotEmpty()) {
        SectionCard(stringResource(R.string.stats_days_by_type)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!allTypes, { allTypes = false }, label = { Text(stringResource(R.string.stats_main_type)) })
                FilterChip(allTypes, { allTypes = true }, label = { Text(stringResource(R.string.stats_all_types)) })
            }
            val max = byType.values.max().toFloat()
            byType.entries.sortedByDescending { it.value }.forEach { (typeId, days) ->
                BarRow(editor.typeName(typeId), days, max, editor.typeColor(typeId))
            }
            Text(
                stringResource(if (allTypes) R.string.stats_all_types_hint else R.string.stats_days_by_type_hint),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    SectionCard(stringResource(R.string.stats_vacation)) {
        Text(stringResource(R.string.stats_vacation_split, stats.vacationDaysDomestic + stats.vacationDaysAbroad, stats.vacationDaysDomestic, stats.vacationDaysAbroad))
    }

    if (stats.topCities.isNotEmpty()) {
        SectionCard(stringResource(R.string.stats_top_cities)) {
            stats.topCities.forEachIndexed { index, (placeId, days) ->
                Text("${index + 1}. ${editor.placeName(placeId)} – ${stringResource(R.string.places_days, days)}")
            }
        }
    }

    if (state.period == StatsPeriod.All) {
        // Statt einer Heatmap über viele Jahre: Kennzahlen je Jahr
        if (state.perYear.isNotEmpty()) {
            SectionCard(stringResource(R.string.stats_per_year)) {
                var openYear by rememberSaveable { mutableStateOf<Int?>(null) }
                YearRow(stringResource(R.string.stats_year), stringResource(R.string.stats_countries), stringResource(R.string.stats_new_short),
                    stringResource(R.string.stats_trips), stringResource(R.string.stats_nights_short), header = true)
                val defaults = state.editor.defaults
                val rows = state.perYear.map { (year, y) ->
                    Triple(year, if (defaults.partialYearStart(year) != null) "$year*" else year.toString(), y)
                } + listOfNotNull(state.beforeDocumented?.let {
                    Triple(0, stringResource(R.string.countries_before_year, defaults.documentedSinceYear), it)
                })
                rows.forEach { (year, label, y) ->
                    val before = year == 0
                    Column(Modifier.fillMaxWidth().clickable { openYear = if (openYear == year) null else year }) {
                        YearRow(label, y.countries.size.toString(), y.newCountries.size.takeIf { it > 0 }?.let { "+$it" } ?: "–",
                            if (before) "–" else y.trips.toString(), if (before) "–" else y.nightsAway.toString())
                        if (openYear == year && y.countries.isNotEmpty()) {
                            Text(
                                y.countries.joinToString(" ") { iso -> (ReferenceData.country(iso)?.flag ?: iso) + if (iso in y.newCountries) "✱" else "" },
                                style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                    }
                }
                defaults.partialYearStart(defaults.documentedSinceYear)?.let {
                    Text(stringResource(R.string.stats_partial_year, Format.fullDate(it)), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state.beforeDocumented != null) {
                    Text(stringResource(R.string.stats_before_documented, defaults.documentedSinceYear), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(stringResource(R.string.stats_per_year_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } else {
        SectionCard(stringResource(R.string.stats_heatmap)) {
            Heatmap(stats, editor, onOpenDay)
        }
    }
}

@Composable
private fun YearRow(c1: String, c2: String, c3: String, c4: String, c5: String, header: Boolean = false) {
    val style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(c1, Modifier.weight(0.8f), style = style)
        listOf(c2, c3, c4, c5).forEach { Text(it, Modifier.weight(1f), style = style) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisitsTab(stats: YearStatsData, editor: EditorData, onOpenPlace: (String) -> Unit, state: StatsUiState) {
    val d = stats.details
    if (d.visitsByCategory.isEmpty()) {
        SectionCard(stringResource(R.string.stats_tab_visits)) { Text(stringResource(R.string.stats_no_visits)) }
        return
    }
    SectionCard(stringResource(R.string.stats_visits_by_category)) {
        val max = d.visitsByCategory.values.max().toFloat()
        d.visitsByCategory.entries.sortedByDescending { it.value }.forEach { (id, count) ->
            BarRow(editor.categoryName(id), count, max, 0xFF2A78D6)
        }
        Text(stringResource(R.string.stats_visits_by_category_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SectionCard(stringResource(R.string.stats_top_places)) {
        RankList(d.topPlaces, editor, onOpenPlace)
    }
    val categories = d.visitsByCategory.entries.sortedByDescending { it.value }.map { it.key }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val category = selected?.takeIf { it in categories } ?: categories.first()
    SectionCard(stringResource(R.string.stats_top_by_category)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            categories.forEach { id ->
                FilterChip(id == category, { selected = id }, label = { Text(editor.categoryName(id)) })
            }
        }
        RankList(d.topPlacesByCategory[category].orEmpty(), editor, onOpenPlace)
    }
    if (state.period == StatsPeriod.All) {
        // Gesamt: „neu“ wäre alles – stattdessen treue und wiederentdeckte Orte (nur wenn vorhanden)
        if (state.loyal.isNotEmpty()) {
            SectionCard(stringResource(R.string.stats_loyal)) {
                state.loyal.forEach { l ->
                    Text(
                        stringResource(R.string.stats_loyal_line, editor.placeName(l.placeId), l.years, l.ofYears),
                        Modifier.fillMaxWidth().clickable { onOpenPlace(l.placeId) }.padding(vertical = 4.dp),
                    )
                }
            }
        }
        if (state.rediscovered.isNotEmpty()) {
            SectionCard(stringResource(R.string.stats_rediscovered)) {
                state.rediscovered.forEach { r ->
                    Text(
                        stringResource(R.string.stats_rediscovered_line, editor.placeName(r.placeId), r.gapYears, r.returnDate.year),
                        Modifier.fillMaxWidth().clickable { onOpenPlace(r.placeId) }.padding(vertical = 4.dp),
                    )
                }
            }
        }
    } else if (d.newCityIds.isNotEmpty() || d.newLocationIds.isNotEmpty()) {
        SectionCard(stringResource(R.string.stats_new_discovered)) {
            if (d.newCityIds.isNotEmpty()) {
                Text(stringResource(R.string.stats_new_cities_n, d.newCityIds.size), style = MaterialTheme.typography.labelLarge)
                Text(namesList(d.newCityIds, editor), style = MaterialTheme.typography.bodySmall)
            }
            if (d.newLocationIds.isNotEmpty()) {
                Text(stringResource(R.string.stats_new_locations_n, d.newLocationIds.size), style = MaterialTheme.typography.labelLarge)
                Text(namesList(d.newLocationIds, editor), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun namesList(ids: List<String>, editor: EditorData): String {
    val shown = ids.take(25).joinToString(", ") { editor.placeName(it) }
    return if (ids.size > 25) shown + " " + stringResource(R.string.stats_more_n, ids.size - 25) else shown
}

@Composable
private fun RankList(items: List<Pair<String, Int>>, editor: EditorData, onOpenPlace: (String) -> Unit) {
    items.forEachIndexed { index, (placeId, count) ->
        Text(
            "${index + 1}. ${editor.placeName(placeId)} – ${stringResource(R.string.stats_times, count)}",
            Modifier.fillMaxWidth().clickable { onOpenPlace(placeId) }.padding(vertical = 4.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TravelTab(stats: YearStatsData, editor: EditorData) {
    val d = stats.details
    SectionCard(stringResource(R.string.stats_tab_travel)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(formatKm(d.totalKm), stringResource(R.string.stats_km_total))
            StatTile(d.flights.toString(), stringResource(R.string.stats_flights))
            StatTile(stats.trips.toString(), stringResource(R.string.stats_trips))
        }
    }
    if (d.transportLegs.isNotEmpty()) {
        SectionCard(stringResource(R.string.stats_transport)) {
            d.transportLegs.entries.sortedByDescending { d.kmByTransport[it.key] ?: 0.0 }.forEach { (mode, legs) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text("${mode.emoji} ${mode.nameDe}", Modifier.weight(1f))
                    Text(stringResource(R.string.stats_legs, legs), Modifier.width(90.dp), style = MaterialTheme.typography.bodySmall)
                    Text(formatKm(d.kmByTransport[mode] ?: 0.0), Modifier.width(90.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(stringResource(R.string.stats_km_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        SectionCard(stringResource(R.string.stats_transport)) { Text(stringResource(R.string.stats_no_transport)) }
    }
}

private fun formatKm(km: Double): String = String.format(Locale.GERMAN, "%,.0f km", km)

@Composable
private fun WorkTab(stats: YearStatsData, editor: EditorData) {
    val workMonths = stats.work.filter { it.homeofficeOnly + it.officeDays + it.businessTripDays > 0 }
    if (workMonths.isEmpty()) {
        SectionCard(stringResource(R.string.stats_work)) { Text(stringResource(R.string.stats_no_work)) }
        return
    }
    // Über mehr als ein Jahr: je Jahr zusammengefasst; über eine Jahresgrenze: Monat mit Jahr („Nov. 25“).
    val years = workMonths.map { it.month.year }.distinct()
    val byYear = workMonths.size > 13 || years.size > 2
    val defaults = editor.defaults
    val since = java.time.YearMonth.from(defaults.documentedSince)
    fun yearLabel(year: Int) = if (defaults.partialYearStart(year) != null) "$year*" else year.toString()
    val partialNote = defaults.partialYearStart(defaults.documentedSince.year)?.let { stringResource(R.string.stats_partial_year, Format.fullDate(it)) }
    if (byYear) {
        // Jahresübersicht: Arbeit, Urlaub und Krankenstand je Jahr
        SectionCard(stringResource(R.string.stats_work_year_overview)) {
            WorkCells(listOf(stringResource(R.string.stats_year), stringResource(R.string.stats_ho_only), stringResource(R.string.stats_office),
                stringResource(R.string.stats_business_short), stringResource(R.string.stats_vacation_short), stringResource(R.string.stats_sick_short),
                stringResource(R.string.stats_work_total_short)), header = true)
            stats.work.filter { !it.month.isBefore(since) }.groupBy { it.month.year }.toSortedMap(compareByDescending { it }).forEach { (year, list) ->
                if (list.sumOf { it.workDays + it.vacationDays + it.sickDays } == 0) return@forEach
                WorkCells(listOf(yearLabel(year), list.sumOf { it.homeofficeOnly }.toString(), list.sumOf { it.officeDays }.toString(),
                    list.sumOf { it.businessTripDays }.toString(), list.sumOf { it.vacationDays }.toString(), list.sumOf { it.sickDays }.toString(),
                    list.sumOf { it.workDays }.toString()))
            }
            val all = stats.work.filter { !it.month.isBefore(since) }
            WorkCells(listOf(stringResource(R.string.stats_total), all.sumOf { it.homeofficeOnly }.toString(), all.sumOf { it.officeDays }.toString(),
                all.sumOf { it.businessTripDays }.toString(), all.sumOf { it.vacationDays }.toString(), all.sumOf { it.sickDays }.toString(),
                all.sumOf { it.workDays }.toString()), header = true)
            Text(stringResource(R.string.stats_work_year_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            partialNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
    SectionCard(stringResource(if (byYear) R.string.stats_work_by_year else R.string.stats_work)) {
        WorkRow(stringResource(if (byYear) R.string.stats_year else R.string.stats_month), stringResource(R.string.stats_ho_only),
            stringResource(R.string.stats_office), stringResource(R.string.stats_hybrid), stringResource(R.string.stats_business), header = true)
        if (byYear) {
            workMonths.groupBy { it.month.year }.toSortedMap(compareByDescending { it }).forEach { (year, list) ->
                WorkRow(
                    yearLabel(year), list.sumOf { it.homeofficeOnly }.toString(), list.sumOf { it.officeDays }.toString(),
                    list.sumOf { it.hybridDays }.toString(), list.sumOf { it.businessTripDays }.toString(),
                )
            }
        } else {
            workMonths.forEach { m ->
                val name = m.month.month.getDisplayName(TextStyle.SHORT, io.github.mario2712.locus.ui.common.Format.locale)
                WorkRow(
                    if (years.size > 1) "$name ${m.month.year % 100}" else name,
                    m.homeofficeOnly.toString(), m.officeDays.toString(), m.hybridDays.toString(), m.businessTripDays.toString(),
                )
            }
        }
        WorkRow(
            stringResource(R.string.stats_total),
            stats.work.sumOf { it.homeofficeOnly }.toString(), stats.work.sumOf { it.officeDays }.toString(),
            stats.work.sumOf { it.hybridDays }.toString(), stats.work.sumOf { it.businessTripDays }.toString(), header = true,
        )
        val avgMonths = workMonths.filter { !it.month.isBefore(since) }.ifEmpty { workMonths }
        fun avg(f: (io.github.mario2712.locus.domain.stats.MonthWork) -> Int) = String.format(Locale.GERMAN, "%.1f", avgMonths.map(f).average())
        WorkRow(stringResource(R.string.stats_avg_month), avg { it.homeofficeOnly }, avg { it.officeDays }, avg { it.hybridDays }, avg { it.businessTripDays })
        Text(stringResource(R.string.stats_work_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (byYear) {
        val lt = io.github.mario2712.locus.domain.stats.LongTermStats
        val typical = lt.typicalMonths(stats.work, since)
        if (typical.isNotEmpty()) {
            SectionCard(stringResource(R.string.stats_typical_month)) {
                WorkRow(stringResource(R.string.stats_month), stringResource(R.string.stats_ho_only), stringResource(R.string.stats_office),
                    stringResource(R.string.stats_business), "", header = true)
                typical.forEach { t ->
                    fun f(x: Double) = String.format(Locale.GERMAN, "%.1f", x)
                    WorkRow(t.month.getDisplayName(TextStyle.SHORT, io.github.mario2712.locus.ui.common.Format.locale), f(t.homeoffice), f(t.office), f(t.businessTrip), "")
                }
                Text(stringResource(R.string.stats_typical_month_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val share = lt.homeofficeShareByYear(stats.work, since).filter { (y, _) -> workMonths.any { it.month.year == y } }
        if (share.isNotEmpty()) {
            SectionCard(stringResource(R.string.stats_ho_share)) {
                // Jahre ohne Homeoffice am Anfang zusammenfassen (z. B. „2014–2019: kein Homeoffice“)
                val asc = share.entries.sortedBy { it.key }
                val leadingZero = asc.takeWhile { (it.value * 100).roundToInt() == 0 }.map { it.key }
                asc.drop(leadingZero.size).reversed().forEach { (year, value) ->
                    BarRow(yearLabel(year), (value * 100).roundToInt(), 100f, 0xFF2A78D6)
                }
                if (leadingZero.isNotEmpty()) {
                    val range = if (leadingZero.size == 1) yearLabel(leadingZero.first()) else "${yearLabel(leadingZero.first())}–${leadingZero.last()}"
                    Text(stringResource(R.string.stats_ho_none, range), style = MaterialTheme.typography.bodySmall)
                }
                Text(stringResource(R.string.stats_ho_share_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                partialNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        val quarters = lt.homeofficeShareByQuarter(stats.work, since)
        if (quarters.size >= 4) {
            SectionCard(stringResource(R.string.stats_ho_quarters)) {
                QuarterChart(quarters)
                Text(stringResource(R.string.stats_ho_quarters_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    // Arbeitsweg je Jahr
    val commute = stats.details.commuteByYear.filterKeys { it >= since.year }
    if (commute.isNotEmpty()) {
        SectionCard(stringResource(R.string.stats_commute)) {
            CommuteRow(stringResource(R.string.stats_year), stringResource(R.string.stats_office_days), stringResource(R.string.stats_commute_km),
                stringResource(R.string.stats_commute_transport), header = true)
            commute.toSortedMap(compareByDescending { it }).forEach { (year, c) ->
                CommuteRow(
                    yearLabel(year), c.officeDays.toString(), formatKm(c.km),
                    c.transport.entries.sortedByDescending { it.value }.take(3).joinToString(" ") { "${it.key.emoji}${it.value}" },
                )
            }
            Text(stringResource(R.string.stats_commute_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    val weekday = stats.details.workByWeekday
    if (weekday.isNotEmpty()) {
        val types = weekday.values.flatMap { it.keys }.distinct().mapNotNull { editor.typesById[it] }.sortedBy { it.sortOrder }
        SectionCard(stringResource(R.string.stats_weekdays)) {
            Row(Modifier.fillMaxWidth()) {
                Text("", Modifier.weight(0.8f))
                types.forEach { Text(it.name, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium) }
            }
            java.time.DayOfWeek.entries.filter { it in weekday }.forEach { day ->
                Row(Modifier.fillMaxWidth()) {
                    Text(day.getDisplayName(TextStyle.SHORT, io.github.mario2712.locus.ui.common.Format.locale), Modifier.weight(0.8f), style = MaterialTheme.typography.bodySmall)
                    types.forEach { t -> Text((weekday[day]?.get(t.id) ?: 0).toString(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall) }
                }
            }
            Text(stringResource(R.string.stats_weekdays_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RecordsTab(stats: YearStatsData, editor: EditorData, onOpenPlace: (String) -> Unit, perYear: List<Pair<Int, YearStatsData>>) {
    val r = stats.details.records
    fun date(d: LocalDate?) = d?.let(Format::fullDate).orEmpty()
    fun range(a: LocalDate?, b: LocalDate?) = if (a != null && b != null) "${Format.fullDate(a)} – ${Format.fullDate(b)}" else date(a)
    SectionCard(stringResource(R.string.stats_tab_records)) {
        RecordRow("🧳", stringResource(R.string.stats_record_longest_trip),
            r.longestTrip?.let { "${io.github.mario2712.locus.ui.trips.tripTitle(it, editor)} · ${stringResource(R.string.trips_days, it.days)} · ${range(it.start, it.end)}" })
        RecordRow("🌍", stringResource(R.string.stats_record_most_countries),
            r.mostCountriesTrip?.let { t ->
                "${io.github.mario2712.locus.ui.trips.tripTitle(t, editor)} · " + t.countryIso2s.mapNotNull { ReferenceData.country(it)?.flag }.joinToString("") + " · ${t.start.year}"
            })
        RecordRow("📍", stringResource(R.string.stats_record_farthest),
            r.farthestPlaceId?.let { "${editor.placeName(it)} · ${formatKm(r.farthestMeters / 1000)}" },
            onClick = r.farthestPlaceId?.let { id -> { onOpenPlace(id) } })
        RecordRow("📅", stringResource(R.string.stats_record_absence),
            r.longestAbsenceDays.takeIf { it > 0 }?.let { days -> stringResource(R.string.stats_record_days_from, days, date(r.longestAbsenceFrom)) })
        RecordRow("⏳", stringResource(R.string.stats_record_pause),
            r.longestPauseDays.takeIf { it > 0 }?.let { days -> stringResource(R.string.stats_record_days_from, days, date(r.longestPauseFrom)) })
        RecordRow("🛣️", stringResource(R.string.stats_record_day_distance),
            r.longestDay?.let { "${formatKm(r.longestDayMeters / 1000)} · ${date(it)}" })
        RecordRow("🗺️", stringResource(R.string.stats_record_day_trip),
            r.farthestDayTripPlaceId?.let { "${editor.placeName(it)} · ${formatKm(r.farthestDayTripMeters / 1000)} · ${date(r.farthestDayTripDate)}" },
            onClick = r.farthestDayTripPlaceId?.let { id -> { onOpenPlace(id) } })
        RecordRow("🏳️", stringResource(R.string.stats_record_favorite_country),
            r.favoriteCountry?.let { iso -> ReferenceData.country(iso)?.let { "${it.flag} ${it.nameDe} · ${stringResource(R.string.places_days, r.favoriteCountryDays)}" } })
        RecordRow("🏨", stringResource(R.string.stats_record_longest_stay),
            r.longestStayPlaceId?.let { "${editor.placeName(it)} · ${stringResource(R.string.stats_nights_n, r.longestStayNights)} · ab ${date(r.longestStayFrom)}" },
            onClick = r.longestStayPlaceId?.let { id -> { onOpenPlace(id) } })
        if (perYear.isNotEmpty()) {
            val mostCountries = perYear.maxByOrNull { it.second.countries.size }?.takeIf { it.second.countries.isNotEmpty() }
            RecordRow("🌍", stringResource(R.string.stats_record_countries_year),
                mostCountries?.let { (y, s) -> "$y · ${s.countries.size} " + s.countries.mapNotNull { ReferenceData.country(it)?.flag }.joinToString("") })
            val mostFlights = perYear.maxByOrNull { it.second.details.flights }?.takeIf { it.second.details.flights > 0 }
            RecordRow("✈️", stringResource(R.string.stats_record_flights_year), mostFlights?.let { (y, s) -> "$y · ${s.details.flights}" })
        }
        RecordRow("🏠", stringResource(R.string.stats_record_ho_streak),
            r.homeofficeStreak.takeIf { it > 0 }?.let { stringResource(R.string.stats_workdays, it) + " · " + range(r.homeofficeStreakFrom, r.homeofficeStreakTo) })
        RecordRow("🏢", stringResource(R.string.stats_record_office_streak),
            r.officeStreak.takeIf { it > 0 }?.let { stringResource(R.string.stats_workdays, it) + " · " + range(r.officeStreakFrom, r.officeStreakTo) })
    }
    val compass = listOf(r.northmost to "N", r.southmost to "S", r.eastmost to "O", r.westmost to "W")
    if (compass.any { it.first != null }) {
        SectionCard(stringResource(R.string.stats_compass)) {
            compass.forEach { (id, dir) ->
                if (id != null) {
                    Row(Modifier.fillMaxWidth().clickable { onOpenPlace(id) }.padding(vertical = 4.dp)) {
                        Text(dir, Modifier.width(28.dp), style = MaterialTheme.typography.titleMedium)
                        Text(editor.placeName(id))
                    }
                }
            }
        }
    }
}

@Composable
private fun SpecialTab(special: SpecialStats, editor: EditorData, onOpenDay: (LocalDate) -> Unit) {
    @Composable
    fun WhereList(list: List<io.github.mario2712.locus.domain.stats.DayWhere>) {
        val abroad = list.count { it.abroad }
        if (abroad > 0) Text(stringResource(R.string.special_abroad_n, abroad), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        list.forEach { w ->
            val flag = w.countryIso2?.let { ReferenceData.country(it)?.flag }.orEmpty()
            Row(Modifier.fillMaxWidth().clickable { onOpenDay(w.date) }.padding(vertical = 3.dp)) {
                Text(w.date.year.toString(), Modifier.width(56.dp), style = MaterialTheme.typography.bodySmall)
                Text("$flag ${editor.placeName(w.placeId)}", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (!special.hasBirthDate) {
        SectionCard(stringResource(R.string.stats_tab_special)) { Text(stringResource(R.string.special_no_birthdate), style = MaterialTheme.typography.bodySmall) }
    }
    special.birthdays.forEach { (name, list) ->
        if (list.isNotEmpty()) SectionCard(stringResource(R.string.special_birthdays, name)) { WhereList(list) }
    }
    if (special.newYearsEve.isNotEmpty()) SectionCard(stringResource(R.string.special_nye)) { WhereList(special.newYearsEve) }
    if (special.christmas.isNotEmpty()) SectionCard(stringResource(R.string.special_christmas)) { WhereList(special.christmas) }
    val ages = special.firstVisitAges
    if (ages.isNotEmpty()) {
        SectionCard(stringResource(R.string.special_first_visit)) {
            val youngest = ages.first()
            val oldest = ages.maxBy { it.age }
            fun name(iso: String) = ReferenceData.country(iso)?.let { "${it.flag} ${it.nameDe}" } ?: iso
            Text(
                stringResource(R.string.special_first_visit_range, name(youngest.countryIso2), youngest.age, name(oldest.countryIso2), oldest.age),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ages.forEach { a ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(name(a.countryIso2), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.special_age, a.age) + " · " + a.firstDate.year, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun RecordRow(emoji: String, label: String, value: String?, onClick: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 6.dp),
    ) {
        Text("$emoji $label", style = MaterialTheme.typography.labelLarge)
        Text(value ?: "–", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun periodLabel(period: StatsPeriod): String = when (period) {
    is StatsPeriod.Year -> stringResource(R.string.stats_period_year, period.year)
    is StatsPeriod.Month -> Format.month(period.month.atDay(1))
    StatsPeriod.Last30 -> stringResource(R.string.stats_period_last30)
    StatsPeriod.All -> stringResource(R.string.stats_period_all)
    is StatsPeriod.Custom -> "${Format.fullDate(period.from)} – ${Format.fullDate(period.to)}"
}

/** Jahr ▾ · Monat ▾ · Letzte 30 Tage · Zeitraum … */
@Composable
private fun PeriodSelector(state: StatsUiState, viewModel: StatsViewModel) {
    var yearMenu by remember { mutableStateOf(false) }
    var monthMenu by remember { mutableStateOf(false) }
    var pickFrom by remember { mutableStateOf(false) }
    var customFrom by remember { mutableStateOf<LocalDate?>(null) }
    val p = state.period
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(p == StatsPeriod.All, { viewModel.select(StatsPeriod.All) }, label = { Text(stringResource(R.string.stats_period_all)) })
        if (p is StatsPeriod.Year) {
            // Gewähltes Jahr: direkt vor/zurück blättern, Antippen öffnet das Jahresraster.
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = state.years.any { it < p.year }, onClick = { viewModel.select(StatsPeriod.Year(state.years.filter { it < p.year }.max())) }) { Text("‹") }
                FilterChip(true, { yearMenu = true }, label = { Text(p.year.toString()) })
                TextButton(enabled = state.years.any { it > p.year }, onClick = { viewModel.select(StatsPeriod.Year(state.years.filter { it > p.year }.min())) }) { Text("›") }
            }
        } else {
            FilterChip(false, { yearMenu = true }, label = { Text(stringResource(R.string.stats_choose_year)) })
        }
        if (p is StatsPeriod.Month) {
            // Gewählter Monat: direkt vor/zurück blättern, Antippen öffnet den Monatswähler.
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { viewModel.select(StatsPeriod.Month(p.month.minusMonths(1))) }) { Text("‹") }
                FilterChip(true, { monthMenu = true }, label = { Text(Format.month(p.month.atDay(1))) })
                TextButton(
                    enabled = p.month < YearMonth.from(viewModel.today),
                    onClick = { viewModel.select(StatsPeriod.Month(p.month.plusMonths(1))) },
                ) { Text("›") }
            }
        } else {
            FilterChip(false, { monthMenu = true }, label = { Text(stringResource(R.string.stats_choose_month)) })
        }
        FilterChip(p == StatsPeriod.Last30, { viewModel.select(StatsPeriod.Last30) }, label = { Text(stringResource(R.string.stats_period_last30)) })
        FilterChip(p is StatsPeriod.Custom, { pickFrom = true }, label = { Text(stringResource(R.string.stats_period_custom)) })
    }
    if (yearMenu) {
        io.github.mario2712.locus.ui.common.YearPickerDialog(
            selected = (p as? StatsPeriod.Year)?.year,
            daysPerYear = state.daysPerYear,
            onDismiss = { yearMenu = false },
            onSelect = { viewModel.select(StatsPeriod.Year(it)); yearMenu = false },
        )
    }
    if (monthMenu) {
        MonthPickerDialog(
            activeMonths = state.activeMonths,
            daysPerYear = state.daysPerYear,
            initial = (p as? StatsPeriod.Month)?.month ?: YearMonth.from(viewModel.today),
            latest = YearMonth.from(viewModel.today),
            onDismiss = { monthMenu = false },
            onSelect = { viewModel.select(StatsPeriod.Month(it)); monthMenu = false },
        )
    }
    if (pickFrom) {
        DatePickerDialogFor(viewModel.today.minusMonths(1), { pickFrom = false }) { from -> customFrom = from; pickFrom = false }
    }
    customFrom?.let { from ->
        DatePickerDialogFor(viewModel.today, { customFrom = null }) { to ->
            viewModel.select(StatsPeriod.Custom(minOf(from, to), maxOf(from, to))); customFrom = null
        }
    }
}

/** „Ohne Arbeit“ und – nur dann – „Dienstreisen mitzählen“. */
@Composable
private fun WorkFilterRow(
    filter: WorkFilter,
    onChange: (WorkFilter) -> Unit,
) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            filter != WorkFilter.ALL,
            { onChange(if (filter == WorkFilter.ALL) WorkFilter.NO_WORK else WorkFilter.ALL) },
            label = { Text(stringResource(R.string.stats_filter_no_work)) },
        )
        if (filter != WorkFilter.ALL) {
            FilterChip(
                filter == WorkFilter.NO_WORK_EXCEPT_BUSINESS_TRIPS,
                { onChange(if (filter == WorkFilter.NO_WORK) WorkFilter.NO_WORK_EXCEPT_BUSINESS_TRIPS else WorkFilter.NO_WORK) },
                label = { Text(stringResource(R.string.stats_filter_business_trips)) },
            )
        }
    }
}

@Composable
private fun StatTile(value: String, label: String, delta: Int? = null) {
    Column {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(value, style = MaterialTheme.typography.headlineMedium)
            if (delta != null) {
                Text(
                    when {
                        delta > 0 -> "▲ $delta"
                        delta < 0 -> "▼ ${-delta}"
                        else -> "±0"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
        }
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun BarRow(label: String, value: Int, max: Float, colorArgb: Long) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.width(110.dp), style = MaterialTheme.typography.bodySmall)
        Box(Modifier.weight(1f).height(12.dp)) {
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(value / max)
                    .background(themedColor(colorArgb), RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)),
            )
        }
        Text(value.toString(), Modifier.width(36.dp), style = MaterialTheme.typography.bodySmall)
    }
}

/** Tabellenzeile mit beliebig vielen Spalten (erste Spalte etwas breiter). */
@Composable
private fun WorkCells(cells: List<String>, header: Boolean = false) {
    val style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall
    Row(Modifier.fillMaxWidth()) {
        cells.forEachIndexed { i, c -> Text(c, Modifier.weight(if (i == 0) 1.15f else 1f), style = style, maxLines = 1) }
    }
}

@Composable
private fun CommuteRow(year: String, days: String, km: String, transport: String, header: Boolean = false) {
    val style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall
    Row(Modifier.fillMaxWidth()) {
        Text(year, Modifier.weight(0.9f), style = style)
        Text(days, Modifier.weight(0.9f), style = style)
        Text(km, Modifier.weight(1.1f), style = style)
        Text(transport, Modifier.weight(1.6f), style = style)
    }
}

/** Homeoffice-Anteil je Quartal als Säulen; Jahreszahlen unter dem ersten Quartal jedes Jahres. */
@Composable
private fun QuarterChart(quarters: List<Pair<Pair<Int, Int>, Double>>) {
    val bar = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(120.dp)) {
        val labelH = 16.dp.toPx()
        val chartH = size.height - labelH
        val slot = size.width / quarters.size
        // Hilfslinie 50 %
        drawLine(grid, androidx.compose.ui.geometry.Offset(0f, chartH / 2), androidx.compose.ui.geometry.Offset(size.width, chartH / 2), strokeWidth = 1f)
        var lastLabelX = -1000f
        quarters.forEachIndexed { i, (key, share) ->
            val h = (chartH * share).toFloat().coerceAtLeast(1f)
            drawRect(bar, topLeft = androidx.compose.ui.geometry.Offset(i * slot + slot * 0.15f, chartH - h), size = androidx.compose.ui.geometry.Size(slot * 0.7f, h))
            val x = i * slot
            if ((key.second == 1 || i == 0) && x - lastLabelX > 36.dp.toPx()) {
                drawText(measurer, "'" + (key.first % 100).toString().padStart(2, '0'), androidx.compose.ui.geometry.Offset(x, chartH + 2.dp.toPx()), style = labelStyle)
                lastLabelX = x
            }
        }
    }
}

@Composable
private fun WorkRow(c1: String, c2: String, c3: String, c4: String, c5: String, header: Boolean = false) {
    val style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall
    Row(Modifier.fillMaxWidth()) {
        Text(c1, Modifier.weight(1.2f), style = style)
        listOf(c2, c3, c4, c5).forEach { Text(it, Modifier.weight(1f), style = style) }
    }
}

/** Jahr als Raster: eine Zeile je Monat, ein Feld je Tag, gefärbt nach Hauptart. */
@Composable
private fun Heatmap(stats: YearStatsData, editor: EditorData, onOpenDay: (LocalDate) -> Unit) {
    val empty = MaterialTheme.colorScheme.surfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        stats.months.forEach { month ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(month.month.getDisplayName(TextStyle.NARROW, io.github.mario2712.locus.ui.common.Format.locale), Modifier.width(14.dp), style = MaterialTheme.typography.labelSmall)
                (1..month.lengthOfMonth()).forEach { day ->
                    val date = month.atDay(day)
                    val type = stats.mainTypeByDate[date]
                    val label = Format.mediumDate(date) + (type?.let { ": " + editor.typeName(it) } ?: "")
                    Box(
                        Modifier.size(8.dp)
                            .background(type?.let { themedColor(editor.typeColor(it)) } ?: empty, RoundedCornerShape(2.dp))
                            .semantics { contentDescription = label }
                            .clickable { onOpenDay(date) },
                    )
                }
            }
        }
        val present = stats.mainTypeByDate.values.distinct().mapNotNull { editor.typesById[it] }.sortedBy { it.sortOrder }
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            present.forEach { type ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TypeDot(type.colorArgb, 10.dp)
                    Text(type.name, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
