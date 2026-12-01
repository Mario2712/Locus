package io.github.mario2712.locus.domain.stats

import io.github.mario2712.locus.domain.model.DatePrecision
import io.github.mario2712.locus.domain.model.PersonId
import io.github.mario2712.locus.domain.model.Stay
import io.github.mario2712.locus.domain.model.Visit
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Eine Lücke: zusammenhängende Tage ohne jeden Eintrag. */
data class Gap(val from: LocalDate, val to: LocalDate) {
    val days: Int get() = ChronoUnit.DAYS.between(from, to).toInt() + 1
}

/**
 * Lückenfinder: Tage seit Beginn der lückenlosen Erfassung, an denen für [person] weder eine Station noch ein
 * Besuch eingetragen ist. Laufende Basen (z. B. Urlaubsunterkunft über mehrere Tage) zählen als eingetragen.
 */
object Gaps {
    fun find(resolved: List<Stay>, visits: List<Visit>, person: PersonId, from: LocalDate, to: LocalDate): List<Gap> {
        if (to.isBefore(from)) return emptyList()
        val covered = HashSet<LocalDate>()
        resolved.filter { person in it.participants && it.precision == DatePrecision.DAY && !it.endDate.isBefore(from) && !it.startDate.isAfter(to) }
            .forEach { s ->
                var d = maxOf(s.startDate, from)
                val end = minOf(s.endDate, to)
                while (!d.isAfter(end)) { covered += d; d = d.plusDays(1) }
            }
        visits.filter { person in it.participants && it.date in from..to }.forEach { covered += it.date }

        val gaps = mutableListOf<Gap>()
        var start: LocalDate? = null
        var d = from
        while (!d.isAfter(to)) {
            if (d !in covered) {
                if (start == null) start = d
            } else if (start != null) {
                gaps += Gap(start, d.minusDays(1)); start = null
            }
            d = d.plusDays(1)
        }
        if (start != null) gaps += Gap(start, to)
        return gaps.asReversed()
    }
}
