package io.github.mario2712.locus.domain.stats

import io.github.mario2712.locus.domain.model.Stay
import io.github.mario2712.locus.domain.model.Visit
import io.github.mario2712.locus.domain.reference.Defaults.JOHANNA
import io.github.mario2712.locus.domain.reference.Defaults.ME
import io.github.mario2712.locus.domain.reference.Defaults.StayTypeIds
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate

class GapsTest {
    private fun d(s: String) = LocalDate.parse(s)

    @Test
    fun `Luecken werden zusammengefasst, Basen und Besuche zaehlen, fremde Eintraege nicht`() {
        val resolved = listOf(
            Stay("a", "home", StayTypeIds.FREE, d("2014-09-01"), participants = setOf(ME)),
            Stay("b", "hotel", StayTypeIds.VACATION, d("2014-09-05"), d("2014-09-07"), participants = setOf(ME), overnight = true),
            Stay("c", "home", StayTypeIds.FREE, d("2014-09-03"), participants = setOf(JOHANNA)),
        )
        val visits = listOf(Visit("v", "lokal", "food", d("2014-09-09"), participants = setOf(ME)))
        val gaps = Gaps.find(resolved, visits, ME, d("2014-09-01"), d("2014-09-10"))
        // neueste zuerst: 10., 8., 2.–4.
        assertEquals(listOf(Gap(d("2014-09-10"), d("2014-09-10")), Gap(d("2014-09-08"), d("2014-09-08")), Gap(d("2014-09-02"), d("2014-09-04"))), gaps)
        assertEquals(3, gaps.last().days)
    }
}
