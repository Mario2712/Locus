package io.github.mario2712.locus.places

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.mario2712.locus.domain.model.Place
import io.github.mario2712.locus.domain.model.PlaceKind
import io.github.mario2712.locus.domain.places.PlaceCandidate
import io.github.mario2712.locus.domain.places.PlaceCandidates
import io.github.mario2712.locus.domain.places.Scripts
import io.github.mario2712.locus.domain.places.PlaceSearch
import io.github.mario2712.locus.domain.repository.PlaceRepository
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** Ergebnis einer Online-Aktion für die UI. */
sealed interface SearchResult<out T> {
    data class Ok<T>(val value: T) : SearchResult<T>
    data object Offline : SearchResult<Nothing>
    /** Suchdienst erreichbar, lehnt aber ab (z. B. 403, 429, 503). */
    data class Rejected(val code: Int) : SearchResult<Nothing>
    data object NoLocation : SearchResult<Nothing>
}

/**
 * Verbindet Online-Ortssuche, Standort und lokale Orte: sucht, übernimmt Treffer (ohne Duplikate,
 * bestehende Orte werden ergänzt) und ermittelt Orte am aktuellen Standort.
 */
@Singleton
class PlaceSearchController @Inject constructor(
    private val search: PlaceSearch,
    private val places: PlaceRepository,
    private val location: DeviceLocation,
    private val offlineCountries: OfflineCountries,
    private val mapsLinks: MapsLinkResolver,
) {
    /** Ergebnis eines aus Google Maps geteilten Orts. */
    data class SharedResolution(
        val name: String?,
        val latitude: Double?,
        val longitude: Double?,
        /** Passende OSM-Treffer (nächste zuerst), höchstens 5. */
        val candidates: List<PlaceCandidate>,
        val offline: Boolean,
    )

    /** Geteilten Maps-Text auswerten: Kurzlink auflösen, Koordinaten lesen, passende OSM-Treffer suchen. */
    suspend fun resolveShared(text: String): SharedResolution? {
        var shared = io.github.mario2712.locus.domain.share.GoogleMapsLink.parseShared(text) ?: return null
        var offline = false
        val url = shared.url
        if (!shared.hasCoordinates && url != null && io.github.mario2712.locus.domain.share.GoogleMapsLink.isShortLink(url)) {
            val long = runCatching { mapsLinks.expand(url) }.onFailure { offline = true }.getOrNull()
            if (long != null) {
                val parsed = io.github.mario2712.locus.domain.share.GoogleMapsLink.fromUrl(long)
                shared = shared.copy(
                    latitude = parsed.latitude, longitude = parsed.longitude,
                    name = shared.name ?: parsed.name, query = parsed.query,
                )
            }
        }
        val query = shared.name ?: shared.query
        val lat = shared.latitude
        val lon = shared.longitude
        val candidates = query?.let { q ->
            runCatching { search.search(q, lat, lon) }.onFailure { offline = true }.getOrNull().orEmpty()
                .map { c -> if (lat != null && lon != null) c.copy(distanceMeters = PlaceCandidates.distanceMeters(lat, lon, c.latitude, c.longitude)) else c }
                .filter { c -> c.distanceMeters == null || c.distanceMeters!! < 2_000 }
                .sortedBy { it.distanceMeters ?: 0.0 }
                .take(5)
        }.orEmpty()
        return SharedResolution(shared.name ?: shared.query, lat, lon, candidates, offline)
    }

    fun hasLocationPermission(): Boolean = location.hasPermission()

    private fun failure(e: Exception): SearchResult<Nothing> =
        (e as? io.github.mario2712.locus.data.places.SearchHttpException)?.let { SearchResult.Rejected(it.code) } ?: SearchResult.Offline

    /** Online-Suche; Treffer nahe [near] (z. B. dem letzten Ort des Tages) bevorzugt, sonst nahe dem Standort. */
    suspend fun search(query: String, near: Pair<Double, Double>? = null): SearchResult<List<PlaceCandidate>> = try {
        val point = near ?: location.takeIf { it.hasPermission() }?.let { runCatching { it.current() }.getOrNull() }?.let { it.latitude to it.longitude }
        val results = search.search(query, point?.first, point?.second)
        SearchResult.Ok(
            if (point == null) results
            else results.map { it.copy(distanceMeters = PlaceCandidates.distanceMeters(point.first, point.second, it.latitude, it.longitude)) },
        )
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        failure(e)
    }

    /**
     * Orte am aktuellen Standort: der genaue Treffer und – falls verschieden – die Stadt dazu
     * (z. B. „Billa“ und „Oberalm“).
     */
    suspend fun nearby(): SearchResult<List<PlaceCandidate>> {
        val here = runCatching { location.current() }.getOrNull() ?: return SearchResult.NoLocation
        return try {
            val hit = search.reverse(here.latitude, here.longitude)?.let { withCity(it) } ?: return SearchResult.Ok(emptyList())
            val city = hit.cityName?.takeIf { hit.kind != PlaceKind.CITY && it != hit.name }?.let { name ->
                runCatching { search.search(name, here.latitude, here.longitude) }.getOrNull()
                    ?.firstOrNull { it.kind == PlaceKind.CITY && it.name.equals(name, ignoreCase = true) }
            }
            SearchResult.Ok(
                listOfNotNull(city, hit).distinctBy { it.osmId }.map {
                    it.copy(distanceMeters = PlaceCandidates.distanceMeters(here.latitude, here.longitude, it.latitude, it.longitude))
                },
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            failure(e)
        }
    }

    /**
     * Übernimmt einen Treffer: bestehender Ort wird ergänzt, sonst neu angelegt.
     * Lokale, Museen usw. werden mit ihrer Stadt verknüpft (Stadt wird bei Bedarf angelegt),
     * damit sie in der Orts-Akte der Stadt mitzählen.
     */
    suspend fun import(found: PlaceCandidate): Place {
        val candidate = withCity(found)
        val all = places.observeAll().first()
        val existing = PlaceCandidates.findExisting(candidate, all)
        var place = existing?.let { PlaceCandidates.enrich(it, candidate) } ?: PlaceCandidates.toPlace(candidate)
        val cityName = candidate.cityName
        if (place.kind != PlaceKind.CITY && place.parentPlaceId == null && cityName != null && !cityName.equals(candidate.name, true)) {
            val city = resolveCity(candidate, cityName, all)
            place = place.copy(parentPlaceId = city.id)
        }
        places.upsert(place)
        return place
    }

    private suspend fun resolveCity(candidate: PlaceCandidate, cityName: String, all: List<Place>): Place {
        PlaceCandidates.findCity(cityName, candidate.countryIso2, all)?.let { return it }
        // Bereits in Landesschrift angelegte Stadt (z. B. „София“) wiederverwenden und dabei in unsere
        // Schreibweise umbenennen, statt eine zweite „Sofia“ anzulegen.
        candidate.localCityName?.let { PlaceCandidates.findCity(it, candidate.countryIso2, all) }?.let { existing ->
            if (Scripts.isLatin(existing.name) || !Scripts.isLatin(cityName)) return existing
            return existing.copy(name = cityName).also { places.upsert(it) }
        }
        val online = runCatching { search.search(cityName, candidate.latitude, candidate.longitude) }.getOrNull()
            ?.firstOrNull { it.kind == PlaceKind.CITY && it.name.equals(cityName, true) && it.countryIso2.equals(candidate.countryIso2, true) }
        val city = online?.let { c ->
            PlaceCandidates.findExisting(c, all)?.let { PlaceCandidates.enrich(it, c) } ?: PlaceCandidates.toPlace(c)
        } ?: PlaceCandidates.cityStub(candidate, cityName)
        places.upsert(city)
        return city
    }

    /** Adresse bzw. nächste Örtlichkeit zu einem Kartenpunkt (mit Abstand zum Punkt). */
    suspend fun describe(latitude: Double, longitude: Double): SearchResult<PlaceCandidate?> = try {
        SearchResult.Ok(
            search.reverse(latitude, longitude)?.let {
                withCity(it).copy(distanceMeters = PlaceCandidates.distanceMeters(latitude, longitude, it.latitude, it.longitude))
            },
        )
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        failure(e)
    }

    /**
     * Stadt zum Treffer ergänzen bzw. lesbar machen: Fehlt sie (z. B. Kloster oder Gipfel auf dem Land),
     * wird die Gemeinde am Punkt nachgeschlagen; ein nicht lateinischer Name (z. B. „София“) wird durch den
     * deutschen Namen ersetzt oder transliteriert. Der Originalname bleibt zum Wiedererkennen erhalten.
     */
    private suspend fun withCity(hit: PlaceCandidate): PlaceCandidate {
        if (hit.kind == PlaceKind.CITY) {
            if (Scripts.isLatin(hit.name)) return hit
            val readable = readableCityName(hit.name, hit.latitude, hit.longitude, hit.countryIso2)
            return hit.copy(name = readable, cityName = readable, localCityName = hit.name)
        }
        val raw = hit.cityName
        if (raw != null && Scripts.isLatin(raw)) return hit
        // Ohne Stadt (z. B. Kloster auf dem Land): Gemeinde am Punkt nachschlagen.
        val local = raw ?: runCatching { search.cityAt(hit.latitude, hit.longitude) }.getOrNull() ?: return hit
        val readable = if (Scripts.isLatin(local)) local else readableCityName(local, hit.latitude, hit.longitude, hit.countryIso2)
        return hit.copy(cityName = readable, localCityName = local.takeIf { it != readable })
    }

    /**
     * Lateinischer Name einer Stadt in Landesschrift: der deutsche Name aus OSM, falls vorhanden
     * („София“ → „Sofia“), sonst transliteriert („Мралино“ → „Mralino“).
     */
    private suspend fun readableCityName(local: String, latitude: Double?, longitude: Double?, countryIso2: String): String {
        val online = runCatching { search.search(local, latitude, longitude) }.getOrNull()?.firstOrNull { c ->
            c.kind == PlaceKind.CITY && c.countryIso2.equals(countryIso2, true) && Scripts.isLatin(c.name) &&
                (latitude == null || longitude == null || PlaceCandidates.distanceMeters(latitude, longitude, c.latitude, c.longitude) < 30_000)
        }
        return online?.name ?: if (Scripts.hasCyrillic(local)) Scripts.transliterate(local) else local
    }

    /** Städte mit Namen in nicht lateinischer Schrift (z. B. aus älteren Suchen). */
    fun foreignScriptCities(all: List<Place>): List<Place> =
        all.filter { it.kind == PlaceKind.CITY && !Scripts.isLatin(it.name) }

    /** Benennt Städte in Landesschrift in die lateinische Schreibweise um; liefert die Anzahl. */
    suspend fun normalizeCityNames(): Int {
        val cities = foreignScriptCities(places.observeAll().first())
        cities.forEach { city ->
            val readable = readableCityName(city.name, city.latitude, city.longitude, city.countryIso2)
            if (readable != city.name) places.upsert(city.copy(name = readable))
        }
        return cities.size
    }

    /** Stadt zu einer Örtlichkeit über ihre Position ermitteln (bei Bedarf angelegt); `null`, wenn keine gefunden. */
    suspend fun cityFor(place: Place): Place? {
        val lat = place.latitude ?: return null
        val lon = place.longitude ?: return null
        val found = search.reverse(lat, lon) ?: return null
        // Liegt der Punkt selbst auf einem Ort (Dorf), ist das die Stadt.
        val hit = withCity(if (found.kind == PlaceKind.CITY) found.copy(kind = PlaceKind.POI) else found)
        val cityName = hit.cityName?.takeIf { !it.equals(place.name, true) } ?: return null
        return resolveCity(hit.copy(countryIso2 = place.countryIso2), cityName, places.observeAll().first())
    }

    /** Land zum Punkt ohne Internet (Fallback, wenn die Rückwärtssuche nichts liefert). */
    suspend fun countryAt(latitude: Double, longitude: Double): String? =
        runCatching { offlineCountries.locate(latitude, longitude) }.getOrNull()

    /** Aktueller Standort, falls erlaubt und verfügbar. */
    suspend fun currentPosition(): Pair<Double, Double>? =
        location.takeIf { it.hasPermission() }?.let { runCatching { it.current() }.getOrNull() }?.let { it.latitude to it.longitude }

    /**
     * Neuer Ort aus einem Kartenpunkt. Wird der vorgeschlagene OSM-Treffer unverändert übernommen und gibt es ihn
     * schon, wird der bestehende Ort ergänzt. Örtlichkeiten werden mit ihrer Stadt verknüpft.
     */
    suspend fun createAt(
        latitude: Double,
        longitude: Double,
        name: String,
        kind: PlaceKind,
        hit: PlaceCandidate,
        parentPlaceId: String? = null,
    ): Place {
        val all = places.observeAll().first()
        var place = PlaceCandidates.fromPoint(hit, latitude, longitude, name, kind)
        place.osmId?.let { osm -> all.firstOrNull { it.osmId == osm } }?.let { existing ->
            val enriched = PlaceCandidates.enrich(existing, hit)
            places.upsert(enriched)
            return enriched
        }
        val cityName = hit.cityName
        if (kind != PlaceKind.CITY && parentPlaceId != null) {
            place = place.copy(parentPlaceId = parentPlaceId)
        } else if (kind != PlaceKind.CITY && cityName != null && !cityName.equals(place.name, true)) {
            place = place.copy(parentPlaceId = resolveCity(hit, cityName, all).id)
        }
        places.upsert(place)
        return place
    }

    /** Setzt bzw. korrigiert die Position eines Orts; fehlende Adresse/Region kommen aus der Rückwärtssuche. */
    suspend fun setPosition(place: Place, latitude: Double, longitude: Double, hit: PlaceCandidate?): Place {
        // Örtlichkeit ohne Stadt: über die Position der passenden Stadt zuordnen.
        val cityName = hit?.cityName
        val parentId = place.parentPlaceId ?: if (place.kind != PlaceKind.CITY && cityName != null && !cityName.equals(place.name, true)) {
            resolveCity(hit, cityName, places.observeAll().first()).id
        } else null
        val updated = place.copy(
            parentPlaceId = parentId,
            latitude = latitude,
            longitude = longitude,
            regionCode = place.regionCode ?: hit?.let { PlaceCandidates.regionCode(place.countryIso2, it.stateName) },
            cityName = place.cityName ?: hit?.cityName,
            address = if (place.kind == PlaceKind.CITY) place.address
            else hit?.takeIf(PlaceCandidates::isAtPoint)?.address ?: place.address,
        )
        places.upsert(updated)
        return updated
    }

    /** Speichert einen bearbeiteten Ort. */
    suspend fun save(place: Place) = places.upsert(place)

    /** Verknüpft einen bestehenden Ort mit einem Treffer (Koordinaten, OSM-ID, Region). */
    suspend fun link(place: Place, candidate: PlaceCandidate): Place {
        val linked = PlaceCandidates.enrich(place.copy(latitude = null, longitude = null, osmId = null), candidate)
            .copy(regionCode = place.regionCode ?: PlaceCandidates.regionCode(place.countryIso2, candidate.stateName))
        places.upsert(linked)
        return linked
    }
}

/** Für Dialoge tief im UI-Baum (Ortsauswahl), bereitgestellt in MainActivity. */
val LocalPlaceSearch = staticCompositionLocalOf<PlaceSearchController?> { null }
