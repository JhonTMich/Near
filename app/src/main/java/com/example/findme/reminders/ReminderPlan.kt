package com.example.findme.reminders

import com.example.findme.data.local.AccountSettings
import com.example.findme.data.local.PersonalOptions
import com.example.findme.data.model.ScheduleDto
import com.example.findme.domain.model.nextOccurrence
import com.example.findme.reminders.ActivityReminders.Next
import java.time.Instant
import java.time.ZonedDateTime

/** Identify a single rule on a single occurrence, including moved classes and overnight shifts. */
internal object ReminderPlan {
    fun items(rows: List<ScheduleDto>, now: ZonedDateTime, settings: AccountSettings): List<Next> {
        if (!settings.reminders) return emptyList()
        val options = settings.options
        val from = now.minusMinutes(15)
        return buildList {
            for (row in rows) {
                val rules = settings.rules(row)
                val travel = row.travelMinutes.takeIf { options.departure && options.activityRules[row.id]?.isEmpty() != true && it > 0 && rules.none { rule -> rule.minutes == it } }
                if (rules.isEmpty() && travel == null) continue
                var cursor = from
                // Include the next recurrence when this one is skipped or today's alarms are paused.
                while (true) {
                    val occurrence = row.nextOccurrence(cursor) ?: break
                    val start = occurrence.window.start
                    val current = occurrence.schedule
                    fun addRule(minutes: Int, alarm: Boolean, departure: Boolean) {
                        val original = Next(current, start, start.minusMinutes(minutes.toLong()), alarm, departure, minutes)
                        val snooze = options.snoozes[original.key]?.takeIf { alarm && it <= start.toInstant().toEpochMilli() }
                        val item = if (snooze == null) original else original.copy(
                            remindAt = Instant.ofEpochMilli(snooze).atZone(now.zone), snoozed = true)
                        if (item.remindAt.isBefore(from)) return
                        if (alarm && options.pausedDay == item.remindAt.toLocalDate().toString()) return
                        if (start > now || (item.snoozed && now < start.plusSeconds(30))) add(item)
                    }
                    for (rule in rules) addRule(rule.minutes, rule.alarm, false)
                    if (travel != null) addRule(travel, false, true)
                    if (start > now.plusDays(2) && options.pausedDay != start.toLocalDate().toString() &&
                        options.skipped.values.none { it == start.toInstant().toEpochMilli() }) break
                    cursor = start
                }
            }
        }.sortedBy { it.remindAt.toInstant() }
    }

    fun future(rows: List<ScheduleDto>, now: ZonedDateTime, settings: AccountSettings, includeSkipped: Boolean = false) =
        items(rows, now, settings).filter { it.remindAt > now && (includeSkipped || it.key !in settings.options.skipped) }

    fun due(items: List<Next>, armed: Set<String>, now: ZonedDateTime) = items.filter {
        it.deliveryId in armed && it.remindAt <= now && it.remindAt >= now.minusMinutes(15)
    }
}

internal fun PersonalOptions.skip(item: Next, skip: Boolean) = copy(
    skipped = if (skip) skipped + (item.key to item.start.toInstant().toEpochMilli()) else skipped - item.key
)
