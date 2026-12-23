package com.example.findme

import com.example.findme.data.model.ScheduleDto
import com.example.findme.domain.model.*
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

/** The night clocks jump forward, 02:00–03:00 does not exist: Madrid skips it on 28 March 2027. */
class ClockChangeScheduleTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val springForward = LocalDate.of(2027, 3, 28)

    @Test fun activityInsideTheSkippedHourKeepsItsLength() {
        val shift = ScheduleDto("gap", "own", 7, "02:00", "03:00", "Guardia", "", "work")
        val window = shift.windowOn(springForward, madrid)
        assertNotNull(window)
        assertEquals(Duration.ofHours(1), Duration.between(window!!.start, window.end))
        assertEquals(3, window.start.hour)
    }

    @Test fun activityOnAnOrdinaryDayIsUnchanged() {
        val shift = ScheduleDto("plain", "own", 7, "02:00", "03:00", "Guardia", "", "work")
        val window = shift.windowOn(springForward.minusWeeks(1), madrid)
        assertNotNull(window)
        assertEquals(2, window!!.start.hour)
        assertEquals(3, window.end.hour)
    }
}
