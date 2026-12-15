package com.example.findme

import com.example.findme.data.local.*
import com.example.findme.data.model.ScheduleDto
import com.example.findme.reminders.ReminderPlan
import com.example.findme.reminders.skip
import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime

class ReminderPlanTest {
    private val now = ZonedDateTime.parse("2026-12-14T08:00:00-05:00[America/Lima]")
    private val a = ScheduleDto("a", "me", 1, "09:00", "09:30", "A", "")
    private val b = a.copy(id = "b", startTime = "09:40", endTime = "11:00", category = "work")
    private val settings = AccountSettings(reminders = true, kindReminders = mapOf(
        ReminderKind.UNIVERSITY_ONSITE to KindReminder(30, true),
        ReminderKind.WORK_ONSITE to KindReminder(60, true)))
    private val rows = listOf(a, b)

    @Test fun nearbyAndSimultaneous() {
        val armed = ReminderPlan.future(rows, now.plusMinutes(30), settings).map { it.deliveryId }.toSet()
        val time = now.plusMinutes(40)
        assertEquals(listOf("b"), ReminderPlan.due(ReminderPlan.items(rows, time, settings), armed, time).map { it.schedule.id })
        val same = listOf(a, b.copy(startTime = "09:30"))
        val plan = ReminderPlan.future(same, now, settings)
        assertEquals(2, ReminderPlan.due(plan, plan.map { it.deliveryId }.toSet(), time).size)
    }

    @Test fun distantOneOffAndIndependentTravel() {
        val plan = ReminderPlan.future(listOf(a.copy(oneOffDate = "2026-12-28", travelMinutes = 45)), now, settings)
        assertEquals(listOf(45, 30), plan.map { it.lead })
        assertTrue(plan.first().departure)
        assertTrue(plan.last().alarm)
    }

    @Test fun snoozesAreIndependentAndInvalidatedByChanges() {
        val first = ReminderPlan.future(rows, now, settings).take(2)
        val snoozes = first.associate { it.key to now.plusMinutes(50).toInstant().toEpochMilli() }
        val updated = settings.copy(options = PersonalOptions(snoozes = snoozes))
        assertEquals(2, ReminderPlan.future(rows, now, updated).count { it.snoozed })
        assertFalse(ReminderPlan.future(listOf(b.copy(startTime = "09:55")), now, updated).any { it.snoozed })
    }

    @Test fun customRulesOverrideKindAndAllowFreeTime() {
        val row = a.copy(category = "free", travelMinutes = 10)
        val rules = listOf(KindReminder(15, true), KindReminder(45, false))
        val edited = settings.copy(options = PersonalOptions(activityRules = mapOf("a" to rules)))
        assertEquals(listOf(45, 15, 10), ReminderPlan.future(listOf(row), now, edited).take(3).map { it.lead })
        val disabled = settings.copy(options = PersonalOptions(activityRules = mapOf("a" to emptyList())))
        assertTrue(ReminderPlan.future(listOf(row), now, disabled).isEmpty())
    }

    @Test fun skippingDoesNotChangeNextWeek() {
        val first = ReminderPlan.future(rows, now, settings).first()
        val skipped = settings.copy(options = settings.options.skip(first, true))
        assertEquals("b", ReminderPlan.future(rows, now, skipped).first().schedule.id)
        assertEquals(first.start.plusWeeks(1), ReminderPlan.future(listOf(a), now, skipped).first().start)
        assertEquals(first, ReminderPlan.future(rows, now, skipped.copy(options = skipped.options.skip(first, false))).first())
    }
}
