package com.example.findme

import com.example.findme.data.model.ScheduleDto
import com.example.findme.domain.model.*
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

/** Classes every Saturday of January 2027 only: the 2nd is the first one and the 30th the last. */
class DateRangeScheduleTest {
    private val lima = ZoneId.of("America/Lima")
    private val course = ScheduleDto("course", "own", 6, "09:00", "12:00", "Curso de enero", "", "university",
        startsOn = "2027-01-02", endsOn = "2027-01-31")

    private fun dates(from: String, through: String) =
        course.occurrences(LocalDate.parse(from), LocalDate.parse(through), lima).map { it.date.toString() }.toList()

    @Test fun occursOnlyBetweenItsDates() {
        assertEquals(listOf("2027-01-02", "2027-01-09", "2027-01-16", "2027-01-23", "2027-01-30"),
            dates("2026-12-01", "2027-03-01"))
    }

    @Test fun saturdaysAreFreeBeforeAndAfter() {
        assertTrue(listOf(course).occurrencesOn(LocalDate.parse("2026-12-26"), lima).isEmpty())
        assertTrue(listOf(course).occurrencesOn(LocalDate.parse("2027-02-06"), lima).isEmpty())
        assertEquals(1, listOf(course).occurrencesOn(LocalDate.parse("2027-01-16"), lima).size)
    }

    @Test fun anOpenEndRunsFromTheFirstDateOnwards() {
        val open = course.copy(endsOn = null)
        assertEquals(listOf("2027-01-02", "2027-01-09"),
            open.occurrences(LocalDate.parse("2026-12-01"), LocalDate.parse("2027-01-10"), lima).map { it.date.toString() }.toList())
    }

    @Test fun nextOccurrenceWaitsForTheFirstDate() {
        val october = LocalDate.parse("2026-10-05").atStartOfDay(lima)
        assertEquals("2027-01-02", course.nextOccurrence(october)?.date?.toString())
        assertNull(course.nextOccurrence(LocalDate.parse("2027-01-30").atTime(13, 0).atZone(lima)))
    }

    @Test fun seriesWhoseDatesNeverMeetDoNotClash() {
        val february = course.copy(id = "later", title = "Curso de febrero", startsOn = "2027-02-01", endsOn = null)
        val always = course.copy(id = "always", title = "Siempre", startsOn = null, endsOn = null)
        assertNull(findScheduleConflict(listOf(course), february))
        assertEquals(course, findScheduleConflict(listOf(course), always))
        assertEquals(course, findScheduleConflict(listOf(course), february.copy(startsOn = "2027-01-31")))
    }

    @Test fun rangeMustBeInOrder() {
        assertNull(validateScheduleRange(null, null))
        assertNull(validateScheduleRange("2027-01-02", null))
        assertNull(validateScheduleRange("2027-01-02", "2027-01-02"))
        assertNotNull(validateScheduleRange("2027-01-31", "2027-01-02"))
    }
}
