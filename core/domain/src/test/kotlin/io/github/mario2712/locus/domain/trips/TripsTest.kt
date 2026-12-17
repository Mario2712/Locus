package io.github.mario2712.locus.domain.trips

import io.github.mario2712.locus.domain.model.DatePrecision
import io.github.mario2712.locus.domain.model.Place
import io.github.mario2712.locus.domain.model.PlaceKind
import io.github.mario2712.locus.domain.model.Stay
import io.github.mario2712.locus.domain.model.TransportMode
import io.github.mario2712.locus.domain.model.Visit
import io.github.mario2712.locus.domain.reference.Defaults.JOHANNA
import io.github.mario2712.locus.domain.reference.Defaults.ME
import io.github.mario2712.locus.domain.reference.Defaults.StayTypeIds
import io.github.mario2712.locus.domain.reference.Defaults.VisitCategoryIds
import io.github.mario2712.locus.domain.stats.PlaceStats
import io.github.mario2712.locus.domain.timeline.Timeline
import io.github.mario2712.locus.domain.timeline.TimelineDays
import io.github.mario2712.locus.domain.usecase.FakeStayRepository
import io.github.mario2712.locus.domain.usecase.JourneyLeg
import io.github.mario2712.locus.domain.usecase.StayCommands
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class TripsTest {
    private val home = "hallein"
    private val places = listOf(
        Place(home, "Hallein", PlaceKind.CITY, "AT", isHomebase = true),
        Place("salzburg", "Salzburg", PlaceKind.CITY, "AT"),
        Place("muc", "Flughafen München", PlaceKind.POI, "DE"),
        Place("szg", "Flughafen Salzburg", PlaceKind.POI, "AT", parentPlaceId = "salzburg"),
        Place("lokal", "Restaurant in Salzburg", PlaceKind.POI, "AT", parentPlaceId = "salzburg"),
        Place("ist", "Flughafen Istanbul", PlaceKind.POI, "TR"),
        Place("taschkent", "Taschkent", PlaceKind.CITY, "UZ"),
        Place("samarkand", "Samarkand", PlaceKind.CITY, "UZ"),
        Place("rom", "Rom", PlaceKind.CITY, "IT"),
        Place("bologna", "Bologna", PlaceKind.CITY, "IT"),
        Place("ljubljana", "Ljubljana", PlaceKind.CITY, "SI"),
    ).associateBy { it.id }
    private val repo = FakeStayRepository()
    private var counter = 0
    private val commands = StayCommands(repo).apply { newId = { "s${++counter}" } }
    private fun d(s: String) = LocalDate.parse(s)

    @Test
    fun `Zwischenstopp nachtraeglich einfuegen und umsortieren`() = runTest {
        commands.journey(
            d("2026-04-30"), setOf(ME),
            listOf(JourneyLeg("muc", setOf(TransportMode.CAR)), JourneyLeg("taschkent", setOf(TransportMode.PLANE))),
            StayTypeIds.VACATION,
        )
        val taschkent = repo.all.first { it.placeId == "taschkent" }
        commands.makeRoomAt(d("2026-04-30"), ME, taschkent.sortIndex)
        repo.upsert(io.github.mario2712.locus.domain.model.Stay("ist", "ist", StayTypeIds.TRANSIT, d("2026-04-30"), participants = setOf(ME), sortIndex = taschkent.sortIndex))
        assertEquals(listOf("muc", "ist", "taschkent"), repo.all.map { it.placeId })
        commands.reorder(listOf(repo.all[0].id, repo.all[2].id, repo.all[1].id))
        assertEquals(listOf("muc", "taschkent", "ist"), repo.all.map { it.placeId })
    }

    @Test
    fun `Abflughafen macht die Heimatstadt nicht zur Reisestadt - Restaurant am Heimreiseabend zaehlt nicht`() = runTest {
        commands.journey(
            d("2025-06-01"), setOf(ME),
            listOf(JourneyLeg("szg", setOf(TransportMode.CAR)), JourneyLeg("ljubljana", setOf(TransportMode.PLANE))),
            StayTypeIds.VACATION,
        )
        commands.returnJourney(d("2025-06-04"), setOf(ME), listOf(JourneyLeg("szg", setOf(TransportMode.PLANE))), home, setOf(TransportMode.CAR), homeDayOffset = 0)
        val dinner = Visit("v", "lokal", VisitCategoryIds.RESTAURANT, d("2025-06-04"), participants = setOf(ME))
        val trip = Trips.derive(repo.all, listOf(dinner), places, ME, home, d("2026-11-21")).single()
        assertEquals(listOf("SI"), trip.countryIso2s)
        assertTrue(trip.visits.isEmpty())

    }

    @Test
    fun `Heimreise mit Landung am Folgetag beendet die Reise erst dann`() = runTest {
        commands.journey(d("2026-06-19"), setOf(ME), listOf(JourneyLeg("taschkent", setOf(TransportMode.PLANE))), StayTypeIds.VACATION)
        commands.returnJourney(
            d("2026-06-23"), setOf(ME),
            listOf(JourneyLeg("ist", setOf(TransportMode.PLANE)), JourneyLeg("muc", setOf(TransportMode.PLANE), dayOffset = 1)),
            home, setOf(TransportMode.CAR), homeDayOffset = 1,
        )
        val trip = Trips.derive(repo.all, emptyList(), places, ME, home, d("2026-11-21")).single()
        assertEquals(d("2026-06-24"), trip.end)
        assertEquals(listOf(d("2026-06-23"), d("2026-06-24"), d("2026-06-24")), repo.all.drop(1).map { it.startDate })
    }

    @Test
    fun `Usbekistan-Reise mit Abflug am Vortag, Weiterreise und Heimreise`() = runTest {
        commands.journey(
            d("2026-04-30"), setOf(ME, JOHANNA),
            listOf(
                JourneyLeg("muc", setOf(TransportMode.CAR)),
                JourneyLeg("ist", setOf(TransportMode.PLANE), dayOffset = 1),
                JourneyLeg("taschkent", setOf(TransportMode.PLANE), dayOffset = 1),
            ),
            StayTypeIds.VACATION,
        )
        commands.journey(d("2026-05-03"), setOf(ME, JOHANNA), listOf(JourneyLeg("samarkand", setOf(TransportMode.TRAIN))), StayTypeIds.VACATION)
        commands.returnHome(d("2026-05-08"), setOf(ME, JOHANNA), home, setOf(TransportMode.PLANE))
        val visits = listOf(Visit("v", "samarkand", VisitCategoryIds.SIGHT, d("2026-05-05"), participants = setOf(ME)))

        val trips = Trips.derive(repo.all, visits, places, ME, home, d("2026-11-21"))
        val trip = trips.single()
        assertEquals(d("2026-04-30"), trip.start)
        assertEquals(d("2026-05-08"), trip.end)
        assertEquals(9, trip.days)
        assertEquals(listOf("taschkent", "samarkand"), trip.basePlaceIds)
        assertEquals(listOf("UZ"), trip.countryIso2s) // Transit DE/TR zählt nicht
        assertFalse(trip.ongoing)
        assertEquals(1, trip.visits.size)
    }

    @Test
    fun `laufende Reise, alter Mehrtages-Eintrag und unscharfe Reise`() = runTest {
        commands.journey(d("2026-11-19"), setOf(ME), listOf(JourneyLeg("bologna")), StayTypeIds.VACATION)
        repo.upsert(Stay("old", "ljubljana", StayTypeIds.VACATION, d("2026-10-02"), d("2026-10-04"), participants = setOf(ME)))
        commands.addPastTrip(listOf("rom"), d("2014-07-01"), d("2014-07-31"), DatePrecision.MONTH, setOf(ME), StayTypeIds.VACATION)

        val trips = Trips.derive(repo.all, emptyList(), places, ME, home, d("2026-11-21"))
        assertEquals(listOf("bologna", "ljubljana", "rom"), trips.map { it.basePlaceIds.single() })
        assertTrue(trips[0].ongoing)
        assertEquals(d("2026-11-21"), trips[0].end)
        assertEquals(DatePrecision.MONTH, trips[2].precision)
    }

    @Test
    fun `vergangene Reise mit genauen Daten hat festes Ende, eintaegig ohne Uebernachtung`() = runTest {
        val multi = commands.addPastTrip(listOf("rom"), d("2019-06-01"), d("2019-06-07"), DatePrecision.DAY, setOf(ME), StayTypeIds.VACATION)
        assertTrue(multi.single().overnight)
        val resolved = Timeline.resolve(repo.all, home, d("2026-11-21"))
        assertEquals(d("2019-06-07"), resolved.single().endDate)
        val single = commands.addPastTrip(listOf("bologna"), d("2018-03-03"), d("2018-03-03"), DatePrecision.DAY, setOf(ME), StayTypeIds.EXCURSION)
        assertFalse(single.single().overnight)
    }

    @Test
    fun `Timeline-Tage und Orts-Akte`() = runTest {
        commands.addStation(d("2026-11-16"), setOf(ME), StayTypeIds.HOMEOFFICE, home)
        commands.addStation(d("2026-11-17"), setOf(ME), StayTypeIds.OFFICE, "salzburg")
        commands.addStation(d("2026-11-18"), setOf(ME), StayTypeIds.OFFICE, "salzburg")
        val visits = listOf(
            Visit("v1", "salzburg", VisitCategoryIds.SHOPPING, d("2026-11-21"), participants = setOf(ME),
                extraCategoryIds = setOf(VisitCategoryIds.RESTAURANT)),
        )
        val resolved = Timeline.resolve(repo.all, home, d("2026-11-21"))
        val days = TimelineDays.build(resolved, visits, ME, d("2026-11-21"))
        assertEquals(listOf(d("2026-11-21"), d("2026-11-18"), d("2026-11-17"), d("2026-11-16")), days.map { it.date })

        val record = PlaceStats.record("salzburg", ME, resolved, visits)
        assertEquals(2, record.stayDays)
        assertEquals(mapOf(StayTypeIds.OFFICE to 2), record.daysByType)
        assertEquals(1, record.visitCount)
        assertEquals(mapOf(VisitCategoryIds.SHOPPING to 1, VisitCategoryIds.RESTAURANT to 1), record.visitsByCategory)
        assertEquals(3, record.totalDays)
        assertEquals(d("2026-11-17"), record.firstDate)
        assertEquals(d("2026-11-21"), record.lastDate)
    }

    @Test
    fun `Orts-Akte einer Stadt zaehlt Besuche in ihren Lokalen und Museen mit`() = runTest {
        commands.addStation(d("2026-11-17"), setOf(ME), StayTypeIds.OFFICE, "salzburg")
        val visits = listOf(
            Visit("v1", "museum", VisitCategoryIds.MUSEUM, d("2026-11-21"), participants = setOf(ME)),
            Visit("v2", "museum", VisitCategoryIds.MUSEUM, d("2026-11-22"), participants = setOf(ME)),
        )
        val resolved = Timeline.resolve(repo.all, home, d("2026-11-22"))
        val city = PlaceStats.record("salzburg", ME, resolved, visits, childPlaceIds = setOf("museum"))
        assertEquals(3, city.totalDays)
        assertEquals(2, city.visitCount)
        assertEquals(mapOf("museum" to 2), city.childVisits)
        assertEquals(1, PlaceStats.record("salzburg", ME, resolved, visits).totalDays)
    }

    @Test
    fun `automatischer Reisename nimmt die Stadt statt des Hotels`() = runTest {
        val withHotel = places + mapOf(
            "linz" to Place("linz", "Linz", PlaceKind.CITY, "AT"),
            "hotel" to Place("hotel", "Hotel X", PlaceKind.POI, "AT", parentPlaceId = "linz"),
        )
        commands.addStation(d("2026-11-11"), setOf(ME), StayTypeIds.BUSINESS_TRIP, "hotel", overnight = true)
        commands.returnHome(d("2026-11-12"), setOf(ME), home)
        val trip = Trips.derive(repo.all, emptyList(), withHotel, ME, home, d("2026-11-21")).single()
        assertEquals("Linz", Trips.defaultTitle(trip, withHotel))

        commands.journey(d("2026-05-01"), setOf(ME), listOf(JourneyLeg("taschkent")), StayTypeIds.VACATION)
        commands.journey(d("2026-05-03"), setOf(ME), listOf(JourneyLeg("samarkand")), StayTypeIds.VACATION)
        commands.returnHome(d("2026-05-08"), setOf(ME), home)
        val uz = Trips.derive(repo.all, emptyList(), withHotel, ME, home, d("2026-11-21")).first { it.start == d("2026-05-01") }
        assertEquals("Taschkent → Samarkand", Trips.defaultTitle(uz, withHotel))
    }

    @Test
    fun `Pendeltage mit Transit ueber den Bahnhof vor der Reise gehoeren nicht dazu`() = runTest {
        // 4. und 5.10.: Bahnhof (Transit) → Büro; ab 6.10. Urlaub in Ljubljana
        listOf("2023-10-04", "2023-10-05").forEachIndexed { i, day ->
            repo.upsert(Stay("t$i", "szg", StayTypeIds.TRANSIT, d(day), participants = setOf(ME), sortIndex = 0))
            repo.upsert(Stay("o$i", "salzburg", StayTypeIds.OFFICE, d(day), participants = setOf(ME), sortIndex = 1))
        }
        commands.journey(d("2023-10-06"), setOf(ME), listOf(JourneyLeg("ljubljana", setOf(TransportMode.TRAIN))), StayTypeIds.VACATION)
        commands.returnHome(d("2023-10-08"), setOf(ME), home, setOf(TransportMode.TRAIN))
        val trip = Trips.derive(repo.all, emptyList(), places, ME, home, d("2026-11-21")).single()
        assertEquals(d("2023-10-06"), trip.start)
        assertTrue(trip.stays.none { it.typeId == StayTypeIds.OFFICE })
    }
}
