package com.example.findme

import com.example.findme.data.model.ScheduleDto
import com.example.findme.domain.model.*
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class TravelWindowTest {
    @Test fun departureBeforeMidnightReservesTimeOnPreviousDay() {
        val monday = LocalDate.parse("2026-12-14")
        val shift = ScheduleDto("s", "me", 1, "21:00", "23:50", "Turno", "")
        val bus = ScheduleDto("b", "me", 2, "00:15", "01:15", "Viaje", "", travelMinutes = 45)
        val day = listOf(shift, bus).withTravelOn(monday, ZoneOffset.UTC)
        assertEquals(monday.atTime(23, 30), day.last().leaveAt.toLocalDateTime())
        assertTrue(day.last().insufficientTravel(day))
        assertFalse(day.last().insufficientTravel(listOf(day.last())))
    }
}
