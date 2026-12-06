package com.example.findme

import com.example.findme.data.local.AccountSettings
import com.example.findme.data.local.KindReminder
import com.example.findme.data.local.ReminderKind
import com.example.findme.data.model.ScheduleDto
import com.example.findme.reminders.ActivityReminders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ReminderKindTest {
    private val lima = ZoneId.of("America/Lima")
    /** Tuesday 17 November 2026, 08:00. */
    private val now = ZonedDateTime.of(2026, 11, 17, 8, 0, 0, 0, lima)
    private fun schedule(id: String, start: String, category: String = "university", modality: String = "presencial") =
        ScheduleDto(id = id, userId = "me", dayOfWeek = 2, startTime = start, endTime = "23:00:00",
            title = id, location = "", category = category, modality = modality)

    @Test fun kindFollowsCategoryAndModality() {
        assertEquals(ReminderKind.UNIVERSITY_ONSITE, ReminderKind.of("university", "presencial"))
        assertEquals(ReminderKind.UNIVERSITY_VIRTUAL, ReminderKind.of("university", "virtual"))
        assertEquals(ReminderKind.WORK_ONSITE, ReminderKind.of("work", "presencial"))
        assertEquals(ReminderKind.WORK_VIRTUAL, ReminderKind.of("work", "virtual"))
        assertEquals(ReminderKind.FREE, ReminderKind.of("free", "virtual"))
        assertEquals(ReminderKind.FREE, ReminderKind.of("meal", null))
        assertEquals(ReminderKind.UNIVERSITY_ONSITE, ReminderKind.of(null, null))
    }

    @Test fun unconfiguredKindsAndFreeTimeNeverScheduleAReminder() {
        val settings = AccountSettings(reminders = true, kindReminders = mapOf(ReminderKind.FREE to KindReminder(30, true)))
        assertFalse(settings.anyAlarm)
        val activities = listOf(schedule("rest", "09:00:00", "free"), schedule("class", "10:00:00"))
        assertNull(ActivityReminders.next(activities, lima, now, ActivityReminders.minutesFor(settings)))
    }

    @Test fun onsiteClassAnHourBeforeAndVirtualClassNever() {
        val settings = AccountSettings(reminders = true, kindReminders = mapOf(
            ReminderKind.UNIVERSITY_ONSITE to KindReminder(60, true),
            ReminderKind.UNIVERSITY_VIRTUAL to KindReminder(0, false)))
        val virtual = schedule("virtual", "09:00:00", modality = "virtual")
        val onsite = schedule("onsite", "11:00:00")
        val next = ActivityReminders.next(listOf(virtual, onsite), lima, now, ActivityReminders.minutesFor(settings))!!
        assertEquals("onsite", next.schedule.id)
        assertEquals(60, next.minutes)
        assertEquals(now.withHour(10), next.remindAt)
        assertNull(ActivityReminders.next(listOf(virtual), lima, now, ActivityReminders.minutesFor(settings)))
    }

    @Test fun eachKindUsesItsOwnLeadTime() {
        val settings = AccountSettings(kindReminders = mapOf(
            ReminderKind.UNIVERSITY_ONSITE to KindReminder(120, false),
            ReminderKind.WORK_ONSITE to KindReminder(10, false)))
        // Class at 10:00 reminds at 08:00; work at 09:00 reminds at 08:50: the class comes first.
        val next = ActivityReminders.next(listOf(schedule("work", "09:00:00", "work"), schedule("class", "10:00:00")),
            lima, now.minusMinutes(1), ActivityReminders.minutesFor(settings))!!
        assertEquals("class", next.schedule.id)
        assertEquals("class empieza en 2 h", ActivityReminders.text(next, next.minutes).first)
    }

    @Test fun anyAlarmOnlyCountsKindsThatRemind() {
        val off = AccountSettings(kindReminders = ReminderKind.entries.associateWith { KindReminder(0, true) })
        assertFalse(off.anyAlarm)
    }
}
