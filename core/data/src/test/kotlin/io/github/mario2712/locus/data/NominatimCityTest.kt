package io.github.mario2712.locus.data

import io.github.mario2712.locus.data.places.NominatimParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NominatimCityTest {
    @Test
    fun `Gemeinde aus Rueckwaertssuche auf Gemeindeebene`() {
        val json = """{"osm_type":"relation","osm_id":1,"addresstype":"municipality","name":"Rila",
            "address":{"municipality":"Rila","state":"Kyustendil","country_code":"bg"}}"""
        assertEquals("Rila", NominatimParser.parseCity(json))
        val town = """{"name":"Sofia","addresstype":"city","address":{"city":"Sofia","country_code":"bg"}}"""
        assertEquals("Sofia", NominatimParser.parseCity(town))
        assertNull(NominatimParser.parseCity("""{"error":"Unable to geocode"}"""))
    }
}
