package com.example.findme.domain.model

import com.example.findme.data.model.SharedSchedules
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

data class FreeSlot(val start: ZonedDateTime, val end: ZonedDateTime)
data class FreeDay(val date: LocalDate, val slots: List<FreeSlot>)

/** Compare the real instants of both schedules before grouping the gaps in the viewer's calendar. */
fun commonFreeTime(
    schedules: SharedSchedules,
    now: Instant,
    allHours: Boolean = false,
    minimumMinutes: Long = 30,
    earliest: LocalTime? = null,
    latest: LocalTime? = null,
    weekendsOnly: Boolean = false
): List<FreeDay> {
    val viewerZone = ZoneId.of(schedules.viewerZone)
    val contactZone = ZoneId.of(schedules.contactZone)
    val firstDay = now.atZone(viewerZone).toLocalDate()
    val through = firstDay.plusDays(7).atStartOfDay(viewerZone).toInstant()
    val firstMinute = now.truncatedTo(ChronoUnit.MINUTES).let { if (it < now) it.plusSeconds(60) else it }
    val busy = (schedules.viewer.withPauses(schedules.viewerPauses).flatMap { row ->
        row.occurrences(firstDay.minusDays(1), firstDay.plusDays(6), viewerZone).toList()
    } + schedules.contact.withPauses(schedules.contactPauses).flatMap { row ->
        val start = now.atZone(contactZone).toLocalDate().minusDays(1)
        val end = through.atZone(contactZone).toLocalDate()
        row.occurrences(start, end, contactZone).toList()
    }).map { occurrence ->
        occurrence.window.start.toInstant().minusSeconds(occurrence.schedule.travelMinutes * 60L) to
            occurrence.window.end.toInstant()
    }
    val busyWindows = (busy + schedules.busy.map { Instant.parse(it.start) to Instant.parse(it.end) })
        .sortedBy { it.first }

    return (0L..6L).map { offset ->
        val date = firstDay.plusDays(offset)
        if (weekendsOnly && date.dayOfWeek !in setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)) {
            return@map FreeDay(date, emptyList())
        }
        val rangeStart = if (allHours) date.atStartOfDay(viewerZone) else date.atTime(8, 0).atZone(viewerZone)
        val rangeEnd = if (allHours) date.plusDays(1).atStartOfDay(viewerZone)
            else date.atTime(22, 0).atZone(viewerZone)
        val dayStart = earliest?.let { maxOf(rangeStart, date.atTime(it).atZone(viewerZone)) } ?: rangeStart
        val dayEnd = (latest?.let { minOf(rangeEnd, date.atTime(it).atZone(viewerZone)) } ?: rangeEnd).toInstant()
        val slots = mutableListOf<FreeSlot>()
        var cursor = maxOf(firstMinute, dayStart.toInstant())
        fun addSlot(end: Instant) {
            if (Duration.between(cursor, end).toMinutes() >= minimumMinutes) {
                slots += FreeSlot(cursor.atZone(viewerZone), end.atZone(viewerZone))
            }
        }
        for ((start, end) in busyWindows) {
            if (end <= cursor) continue
            if (start >= dayEnd) break
            addSlot(start)
            cursor = maxOf(cursor, end)
            if (cursor >= dayEnd) break
        }
        addSlot(dayEnd)
        FreeDay(date, slots)
    }
}
