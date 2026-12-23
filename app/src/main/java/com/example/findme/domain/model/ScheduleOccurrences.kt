package com.example.findme.domain.model

import com.example.findme.data.model.ScheduleDto
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

data class ScheduleOccurrence(val schedule: ScheduleDto, val originalDate: LocalDate, val window: ScheduleWindow) {
    val date: LocalDate get() = window.start.toLocalDate()
    val leaveAt: ZonedDateTime get() = window.start.minusMinutes(schedule.travelMinutes.toLong())
}

/** Dates are interpreted in the schedule owner's zone. Overnight occurrences keep their original start date. */
fun ScheduleDto.occurrences(from: LocalDate, through: LocalDate, zone: ZoneId): Sequence<ScheduleOccurrence> {
    if (from.isAfter(through)) return emptySequence()
    oneOffDate?.let { value ->
        val date = runCatching { LocalDate.parse(value) }.getOrNull() ?: return emptySequence()
        if (date.isBefore(from) || date.isAfter(through)) return emptySequence()
        return listOfNotNull(occurrence(date, date, zone)).asSequence()
    }
    val first = from.with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.of(dayOfWeek)))
    val recurring = generateSequence(first) { it.plusWeeks(1) }
        .takeWhile { !it.isAfter(through) }
        .filter { repeatsInWeek(it) && !occurrenceExceptions.containsKey(it.toString()) }
        .mapNotNull { occurrence(it, it, zone) }
    val moved = occurrenceExceptions.asSequence().mapNotNull { (original, exception) ->
        val originalDate = runCatching { LocalDate.parse(original) }.getOrNull() ?: return@mapNotNull null
        val date = exception.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@mapNotNull null
        if (date.isBefore(from) || date.isAfter(through) || exception.cancelled) return@mapNotNull null
        copy(
            dayOfWeek = date.dayOfWeek.value,
            startTime = exception.startTime ?: return@mapNotNull null,
            endTime = exception.endTime ?: return@mapNotNull null,
            endsNextDay = exception.endsNextDay
        ).occurrence(originalDate, date, zone)
    }
    return recurring + moved
}

private fun ScheduleDto.occurrence(original: LocalDate, date: LocalDate, zone: ZoneId): ScheduleOccurrence? =
    windowOn(date, zone)?.let { ScheduleOccurrence(this, original, it) }

fun List<ScheduleDto>.occurrencesOn(date: LocalDate, zone: ZoneId): List<ScheduleOccurrence> =
    asSequence().flatMap { it.occurrences(date.minusDays(1), date, zone) }
        .filter { it.window.end.isAfter(date.atStartOfDay(zone)) }
        .sortedBy { it.window.start.toInstant() }
        .toList()

/** An exception can suppress at most one weekly start. Include an extra week if today's start passed. */
fun ScheduleDto.nextOccurrence(after: ZonedDateTime): ScheduleOccurrence? {
    // A series that has not begun yet is searched from its first date, however far that is.
    val from = startsOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?.takeIf { it.isAfter(after.toLocalDate()) } ?: after.toLocalDate()
    val interval = if (cycleWeek == 0) 1L else 2L
    val lastRecurring = oneOffDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?: from.plusWeeks((occurrenceExceptions.size.toLong() + 1) * interval)
    return occurrences(from, lastRecurring, after.zone)
        .filter { it.window.start.isAfter(after) }
        .minByOrNull { it.window.start.toInstant() }
}

/** Also includes trips starting the evening before an early appointment. */
fun List<ScheduleDto>.withTravelOn(day: LocalDate, zone: ZoneId): List<ScheduleOccurrence> {
    val end = day.plusDays(1).atStartOfDay(zone)
    return flatMap { it.occurrences(day.minusDays(1), day.plusDays(1), zone).toList() }
        .filter { it.window.end > day.atStartOfDay(zone) && it.leaveAt < end }
        .sortedBy { it.leaveAt.toInstant() }
}

fun ScheduleOccurrence.insufficientTravel(others: List<ScheduleOccurrence>) =
    schedule.travelMinutes > 0 && others.any {
        it != this && it.window.end > leaveAt && it.window.start < window.start
    }
