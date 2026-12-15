package com.example.findme

import com.example.findme.data.local.PersonalOptions
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class PersonalOptionsTest {
    private val day = ZonedDateTime.parse("2026-12-14T00:00:00-05:00")
    @Test fun quietHoursSpanMidnightAndExcludeEnd() {
        val options = PersonalOptions(quiet = true)
        assertTrue(options.silenced("a", day.withHour(22)))
        assertTrue(options.silenced("a", day))
        assertFalse(options.silenced("a", day.withHour(7)))
        assertFalse(options.silenced("a", day.withHour(20)))
    }
    @Test fun muteExpiresAndOnlyAppliesToOneContact() {
        val options = PersonalOptions(mutedUntil = mapOf("a" to day.plusHours(8).toInstant().toEpochMilli()))
        assertTrue(options.silenced("a", day))
        assertFalse(options.silenced("b", day))
        assertFalse(options.silenced("a", day.plusHours(8)))
    }
}
