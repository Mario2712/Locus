package io.github.mario2712.locus.domain.places

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScriptsTest {
    @Test
    fun `lateinische Schrift erkennen`() {
        assertTrue(Scripts.isLatin("Hallein"))
        assertTrue(Scripts.isLatin("Škofja Loka, Zürich 2"))
        assertFalse(Scripts.isLatin("София"))
        assertFalse(Scripts.isLatin("東京"))
    }

    @Test
    fun `kyrillische Ortsnamen transliterieren`() {
        assertEquals("Mralino", Scripts.transliterate("Мралино"))
        assertEquals("Sofiya", Scripts.transliterate("София"))
        assertEquals("Aerogarata", Scripts.transliterate("Аерогарата"))
        assertEquals("Shtip", Scripts.transliterate("Щип"))
        assertEquals("Rilski manastir", Scripts.transliterate("Рилски манастир"))
    }
}
