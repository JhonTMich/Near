package com.example.findme

import com.example.findme.data.local.GoogleCalendarEvent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleCalendarEventTest {
    private val lima = ZoneId.of("America/Lima")
    private val monday = LocalDate.of(2026, 12, 14)

    @Test
    fun allDayDatesStayTheSameInZonesOnEitherSideOfUtc() {
        val event = event("2026-12-14T00:00:00Z", "2026-12-16T00:00:00Z", allDay = true)

        listOf(lima, ZoneId.of("Pacific/Auckland")).forEach { zone ->
            assertEquals(monday.atStartOfDay(zone), event.window(zone).start)
            assertTrue(event.occursOn(monday, zone))
            assertTrue(event.occursOn(monday.plusDays(1), zone))
            assertFalse(event.occursOn(monday.minusDays(1), zone))
            assertFalse(event.occursOn(monday.plusDays(2), zone))
        }
    }

    @Test
    fun overnightEventsAppearOnBothLocalDays() {
        val event = event("2026-12-15T03:30:00Z", "2026-12-15T06:15:00Z")

        assertEquals(22, event.window(lima).start.hour)
        assertTrue(event.occursOn(monday, lima))
        assertTrue(event.occursOn(monday.plusDays(1), lima))
        assertFalse(event.occursOn(monday.plusDays(2), lima))
    }

    @Test
    fun midnightIsExclusiveForEndsAndInclusiveForStarts() {
        val eventEndingAtMidnight = event("2026-12-15T03:30:00Z", "2026-12-15T05:00:00Z")
        val eventAtMidnight = event("2026-12-15T05:00:00Z", "2026-12-15T05:00:00Z")

        assertFalse(eventEndingAtMidnight.occursOn(monday.plusDays(1), lima))
        assertFalse(eventAtMidnight.occursOn(monday, lima))
        assertTrue(eventAtMidnight.occursOn(monday.plusDays(1), lima))
    }

    private fun event(start: String, end: String, allDay: Boolean = false) =
        GoogleCalendarEvent("Evento", null, Instant.parse(start), Instant.parse(end), allDay, busy = true)
}
