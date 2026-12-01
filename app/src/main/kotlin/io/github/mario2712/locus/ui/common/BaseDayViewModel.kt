package io.github.mario2712.locus.ui.common

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.mario2712.locus.domain.model.EntrySource
import io.github.mario2712.locus.domain.model.PatternRule
import io.github.mario2712.locus.domain.model.Place
import io.github.mario2712.locus.domain.model.Stay
import io.github.mario2712.locus.domain.model.TransportMode
import io.github.mario2712.locus.domain.model.Visit
import io.github.mario2712.locus.domain.reference.Defaults
import io.github.mario2712.locus.domain.repository.PatternRuleRepository
import io.github.mario2712.locus.domain.repository.StayRepository
import io.github.mario2712.locus.domain.repository.VisitRepository
import io.github.mario2712.locus.domain.timeline.Timeline
import io.github.mario2712.locus.domain.usecase.AustrianHolidays
import io.github.mario2712.locus.domain.usecase.DayInsights
import io.github.mario2712.locus.domain.usecase.DaySuggester
import io.github.mario2712.locus.domain.usecase.DaySuggestion
import io.github.mario2712.locus.domain.usecase.StayCombo
import io.github.mario2712.locus.ui.editor.JourneyDraft
import io.github.mario2712.locus.ui.editor.StayDraft
import io.github.mario2712.locus.ui.editor.VisitDraft
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Zustand eines Tages für das [DayPanel]. */
data class DayState(
    val date: LocalDate,
    val isToday: Boolean = false,
    val holiday: String? = null,
    /** Basis am Morgen (Übernachtungsort der Vornacht), `null` = Homebase. */
    val baseAtStart: Stay? = null,
    /** Basis am Abend, `null` = Homebase. */
    val baseAtEnd: Stay? = null,
    /** Tag der laufenden Reise (1 = erster Tag), sonst `null`. */
    val tripDay: Int? = null,
    /** Reise, zu der der Tag gehört (für Name und Umbenennen). */
    val trip: io.github.mario2712.locus.domain.trips.TripSummary? = null,
    val stations: List<StayItem> = emptyList(),
    /** Einträge, an denen „Ich“ nicht beteiligt ist (z. B. nur Johanna). */
    val otherStations: List<StayItem> = emptyList(),
    val visits: List<VisitItem> = emptyList(),
    val suggestion: DaySuggestion? = null,
    val combos: List<StayCombo> = emptyList(),
    val recentVisitPlaces: List<String> = emptyList(),
    /** Vorschläge für Besuche: Örtlichkeiten in den Städten des Tages, dann zuletzt besuchte Orte. */
    val visitSuggestions: List<String> = emptyList(),
    val editor: EditorData = EditorData(),
    /** Ausgangspunkte für Karte und Ortssuche: zuletzt erfasster Eintrag des Tages, dann Unterkunft bzw. Homebase. */
    val anchorPlaceIds: List<String> = emptyList(),
) {
    val onTrip: Boolean get() = baseAtEnd != null
}

/** Rohdaten, aus denen Tageszustände berechnet werden. */
data class TimelineInputs(
    val stays: List<Stay> = emptyList(),
    val visits: List<Visit> = emptyList(),
    val rules: List<PatternRule> = emptyList(),
    val editor: EditorData = EditorData(),
    /** Aufgelöste Timeline aus dem gemeinsamen Zwischenspeicher. */
    val resolved: List<Stay> = emptyList(),
    val snapshot: TimelineSnapshot? = null,
)

/**
 * Gemeinsame Logik für Heute-Screen und Tagesansicht: Stationen-Kette, Basis/Reise,
 * Vorschlag, Schnellaktionen, Besuche.
 */
abstract class BaseDayViewModel(
    timelineCache: TimelineCache,
    patterns: PatternRuleRepository,
    private val editorCatalog: EditorCatalog,
    private val suggester: DaySuggester,
    protected val actions: StationActions,
) : ViewModel() {

    abstract val date: LocalDate
    abstract val today: LocalDate
    protected val me = Defaults.ME

    private val messageChannel = Channel<UiMessage>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    // Gemeinsamer Zwischenspeicher statt eigener Datenbankabfrage und eigener Auflösung der Timeline
    protected val inputs: Flow<TimelineInputs> = combine(timelineCache.snapshot, patterns.observeAll()) { snap, r ->
        TimelineInputs(snap.stays, snap.visits, r, snap.editor, snap.resolved, snap)
    }

    protected fun buildDayState(input: TimelineInputs): DayState {
        lastInputs = input
        val editor = input.editor
        val homes = editor.homebases
        val homeId = homes.at(date)
        val resolved = input.resolved
        val raw = input.stays.filter { it.covers(date) && (it.startDate == date || !it.overnight) }
            .sortedWith(compareBy({ if (it.startDate < date) 0 else 1 }, { it.sortIndex }))
        val own = raw.filter { me in it.participants }
        val baseAtStart = Timeline.baseAtStart(date, me, resolved)
        val baseAtEnd = Timeline.baseAtEnd(date, me, resolved, homes, today)
        val tripBase = baseAtEnd ?: baseAtStart
        val dayVisits = input.visits.filter { it.date == date }.sortedBy { it.time }

        val currentPlace = own.lastOrNull()?.placeId ?: baseAtStart?.placeId ?: homeId
        val anchors = io.github.mario2712.locus.domain.usecase.MapAnchors.forDay(
            date, me, input.stays, input.visits, baseAtStart?.placeId ?: baseAtEnd?.placeId, homeId,
        )
        return DayState(
            anchorPlaceIds = anchors,
            date = date,
            isToday = date == today,
            holiday = AustrianHolidays.nameOf(date),
            baseAtStart = baseAtStart,
            baseAtEnd = baseAtEnd,
            tripDay = tripBase?.let { ChronoUnit.DAYS.between(Timeline.tripStart(it, me, resolved), date).toInt() + 1 },
            trip = tripBase?.let {
                (input.snapshot?.myTrips ?: io.github.mario2712.locus.domain.trips.Trips.derive(input.stays, input.visits, editor.placesById, me, homes, today))
                    .firstOrNull { t -> t.precision == io.github.mario2712.locus.domain.model.DatePrecision.DAY && date in t.start..t.end }
            },
            stations = own.map(editor::stayItem),
            otherStations = raw.filterNot { me in it.participants }.map(editor::stayItem),
            visits = dayVisits.map(editor::visitItem),
            suggestion = if (own.isEmpty() && baseAtStart == null) {
                suggester.suggest(date, me, input.rules, editor.typesById, editor.templatesById)
                    ?.takeIf { s -> s.steps.all { it.placeId in editor.placesById } }
            } else {
                null
            },
            // Nur die letzten gut 13 Monate durchsuchen – genügt für „zuletzt genutzt“ und spart das Sortieren aller Jahre
            combos = DayInsights.recentCombos(me, input.stays.filter { it.startDate.isAfter(today.minusDays(400)) }.ifEmpty { input.stays }, limit = 5, excludePlaceId = currentPlace)
                .filter { it.placeId in editor.placesById && it.stayTypeId in editor.typesById },
            recentVisitPlaces = DayInsights.recentVisitPlaces(me, input.visits).filter { it in editor.placesById },
            visitSuggestions = run {
                val dayCities = (own.map { it.placeId } + listOfNotNull(baseAtStart?.placeId, homeId))
                    .mapNotNull { id -> editor.placesById[id]?.let { p -> if (p.kind == io.github.mario2712.locus.domain.model.PlaceKind.CITY) p.id else p.parentPlaceId } }
                    .toSet()
                val inDayCities = editor.places.filter { it.parentPlaceId in dayCities }.map { it.id }
                (dayCities.toList() + inDayCities + DayInsights.recentVisitPlaces(me, input.visits, limit = 8))
                    .filter { it in editor.placesById }.distinct()
            },
            editor = editor,
        )
    }

    private var lastInputs = TimelineInputs()

    private fun send(message: UiMessage) = messageChannel.trySend(message)

    /**
     * Führt eine Änderung mit „Rückgängig“ aus. Verglichen wird nur der Bereich um diesen Tag
     * (Vortag bis [extraTo] bzw. Folgetag) und – falls angegeben – [alsoDates], etwa ein geändertes Datum.
     */
    private suspend fun sendUndoable(
        vararg alsoDates: LocalDate,
        extraTo: LocalDate = date.plusDays(1),
        block: suspend () -> UiMessage,
    ) {
        val dates = alsoDates.toList() + date.minusDays(1) + extraTo
        send(actions.undo.record(dates.min(), dates.max(), block))
    }

    /** Letzte Änderung zurücknehmen. */
    fun undo() = viewModelScope.launch { if (actions.undo.undo()) send(UiMessage.Undone) }
    private fun live() = liveTimeFor(date, today)

    /** Teilnehmer für neue Einträge: während einer Reise die Reisenden, sonst Alltags-Standard. */
    fun defaultParticipants(state: DayState, typeId: String? = null): Set<io.github.mario2712.locus.domain.model.PersonId> =
        (state.baseAtEnd ?: state.baseAtStart)?.participants ?: state.editor.defaults.participantsFor(typeId)

    /** Vorlage übernehmen (leerer Tag: ganz, sonst hinten angehängt). */
    fun applyTemplate(template: io.github.mario2712.locus.domain.model.DayTemplate, state: DayState) = viewModelScope.launch {
        sendUndoable {
            actions.insertTemplate(date, Defaults.ME, template.steps) { step -> defaultParticipants(state, step.stayTypeId) }
        }
    }

    fun prefillTransport(placeId: String?): Set<TransportMode> =
        if (placeId == null || !lastInputs.editor.defaults.prefillTransport) emptySet()
        else DayInsights.lastTransportTo(placeId, lastInputs.stays)

    fun confirmSuggestion(suggestion: DaySuggestion, state: DayState) = viewModelScope.launch {
        sendUndoable { actions.insertTemplate(date, Defaults.ME, suggestion.steps) { step -> defaultParticipants(state, step.stayTypeId) } }
    }

    fun quickStation(combo: StayCombo, state: DayState) = viewModelScope.launch {
        sendUndoable { actions.addStation(
                date, defaultParticipants(state, combo.stayTypeId), combo.stayTypeId, combo.placeId,
                prefillTransport(combo.placeId), overnight = false, liveTime = live(),
            )
        }
    }

    fun newStationDraft(state: DayState, typeId: String? = null) = StayDraft(
        startDate = date,
        typeId = typeId,
        participants = defaultParticipants(state, typeId),
        overnight = state.editor.defaultOvernight(typeId),
        startTime = live(),
    )

    fun saveStation(draft: StayDraft) = viewModelScope.launch { sendUndoable(draft.startDate, draft.endDate) { actions.saveStation(draft) } }

    /**
     * Neue Station vor bzw. nach [anchor] einfügen. Vorschlag: selber Tag wie [anchor], wählbar auch Vortag
     * (davor) bzw. Folgetag (danach); Art Transit bei Umstiegen, sonst wie [anchor].
     */
    fun insertDraft(state: DayState, anchor: io.github.mario2712.locus.domain.model.Stay, before: Boolean): StayDraft {
        val day = anchor.startDate
        val transit = anchor.typeId == Defaults.StayTypeIds.TRANSIT || (before && TransportMode.PLANE in anchor.transport)
        val typeId = if (transit) Defaults.StayTypeIds.TRANSIT else anchor.typeId
        return newStationDraft(state, typeId).copy(
            startDate = day, endDate = day, startTime = null, overnight = false,
            participants = anchor.participants,
            transport = if (before) anchor.transport else emptySet(),
            insertAnchor = day,
            insertIndex = if (before) anchor.sortIndex else anchor.sortIndex + 1,
            dateOptions = if (before) listOf(day.minusDays(1), day) else listOf(day, day.plusDays(1)),
        )
    }

    fun reorderStations(orderedIds: List<String>) = viewModelScope.launch { sendUndoable { actions.reorderStations(orderedIds) } }
    fun deleteStation(id: String) = viewModelScope.launch { sendUndoable { actions.deleteStation(id) } }

    fun journey(draft: JourneyDraft) = viewModelScope.launch {
        sendUndoable(extraTo = date.plusDays(JOURNEY_DAYS)) { actions.journey(date, draft.participants, draft.legs, draft.typeId, live()) }
    }

    fun returnHome(state: DayState, draft: io.github.mario2712.locus.ui.editor.ReturnDraft) = viewModelScope.launch {
        val arrival = date.plusDays(draft.homeDayOffset.toLong())
        val home = state.editor.homebaseAt(arrival) ?: state.editor.homebase ?: return@launch
        sendUndoable(extraTo = date.plusDays(JOURNEY_DAYS)) { actions.returnJourney(date, defaultParticipants(state), draft.stops, home.id, draft.homeTransport, draft.homeDayOffset, live()) }
    }

    fun newVisitDraft(state: DayState, placeId: String? = null) =
        VisitDraft(date = date, placeId = placeId, participants = defaultParticipants(state))

    fun renameTrip(trip: io.github.mario2712.locus.domain.trips.TripSummary, title: String) =
        viewModelScope.launch { send(actions.renameTrip(trip, title)) }

    fun saveVisit(draft: VisitDraft) = viewModelScope.launch { sendUndoable(draft.date) { actions.saveVisit(draft, live()) } }
    fun deleteVisit(id: String) = viewModelScope.launch { sendUndoable { actions.deleteVisit(id) } }

    suspend fun createPlace(draft: PlaceDraft): Place = editorCatalog.createPlace(draft)

    private companion object {
        /** Reichweite von Hin- und Rückreise (Ankunft an Folgetagen) für „Rückgängig“. */
        const val JOURNEY_DAYS = 7L
    }
}
