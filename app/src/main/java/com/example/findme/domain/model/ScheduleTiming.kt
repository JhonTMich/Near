package com.example.findme.domain.model

import com.example.findme.data.model.ScheduleDto
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

private const val DAY_NANOS = 86_400_000_000_000L
private const val WEEK_NANOS = DAY_NANOS * 7
private val endOfDay = Regex("24:00(?::00(?:\\.0+)?)?")

internal fun scheduleTimeNanos(value: String): Long =
    if (endOfDay.matches(value.trim())) DAY_NANOS else LocalTime.parse(value.trim()).toNanoOfDay()

fun ScheduleDto.continuesOn(day: Int): Boolean =
    endsNextDay && day == dayOfWeek % 7 + 1 && runCatching { scheduleTimeNanos(endTime) > 0 }.getOrDefault(false)

fun ScheduleDto.occursOn(day: Int): Boolean = dayOfWeek == day || continuesOn(day)

fun List<ScheduleDto>.schedulesForDay(day: Int): List<ScheduleDto> =
    filter { it.occursOn(day) }
        .sortedBy { if (it.continuesOn(day)) 0L else runCatching { scheduleTimeNanos(it.startTime) }.getOrDefault(0) }

private data class WeeklySpan(val start: Long, val end: Long) {
    fun overlaps(other: WeeklySpan) = start < other.end && other.start < end
}

private val cycleAnchor = LocalDate.of(2026, 12, 7)

fun cycleWeek(date: LocalDate): Int {
    val days = java.time.temporal.ChronoUnit.DAYS.between(cycleAnchor, date)
    return (Math.floorMod(Math.floorDiv(days, 7L), 2L) + 1).toInt()
}

internal fun ScheduleDto.repeatsInWeek(date: LocalDate): Boolean =
    (cycleWeek == 0 || cycleWeek == cycleWeek(date)) && runsOn(date)

/** Whether [date] is one of the dates a weekly activity runs between. ISO dates compare as text. */
internal fun ScheduleDto.runsOn(date: LocalDate): Boolean {
    val day = date.toString()
    val first = startsOn
    val last = endsOn
    return (first == null || day >= first) && (last == null || day <= last)
}

/** Two series can only clash if there is a date both of them run on. */
private fun ScheduleDto.datesMeet(other: ScheduleDto): Boolean {
    val first = startsOn
    val last = endsOn
    val otherFirst = other.startsOn
    val otherLast = other.endsOn
    return (last == null || otherFirst == null || otherFirst <= last) &&
        (otherLast == null || first == null || first <= otherLast)
}

private fun ScheduleDto.weeklySpans(): List<WeeklySpan> =
    (1..2).filter { cycleWeek == 0 || cycleWeek == it }.flatMap { week ->
        val dayStart = (week - 1) * WEEK_NANOS + (dayOfWeek - 1) * DAY_NANOS
        val start = dayStart + scheduleTimeNanos(startTime)
        val end = dayStart + scheduleTimeNanos(endTime) + if (endsNextDay) DAY_NANOS else 0
        val boundary = 2 * WEEK_NANOS
        if (end > boundary) listOf(WeeklySpan(start, boundary), WeeklySpan(0, end - boundary))
        else listOf(WeeklySpan(start, end))
    }

internal fun ScheduleDto.overlaps(other: ScheduleDto): Boolean =
    datesMeet(other) && weeklySpans().any { span -> other.weeklySpans().any(span::overlaps) }

data class ScheduleWindow(val start: ZonedDateTime, val end: ZonedDateTime)

fun ScheduleDto.activeWindow(now: ZonedDateTime): ScheduleWindow? {
    val date = when {
        dayOfWeek == now.dayOfWeek.value -> now.toLocalDate()
        continuesOn(now.dayOfWeek.value) -> now.toLocalDate().minusDays(1)
        else -> return null
    }
    if (isOneOff && date.toString() != oneOffDate || !repeatsInWeek(date)) return null
    val window = windowOn(date, now.zone) ?: return null
    return window.takeIf { !now.isBefore(it.start) && now.isBefore(it.end) }
}

internal fun ScheduleDto.windowOn(date: LocalDate, zone: ZoneId): ScheduleWindow? {
    val startNanos = runCatching { scheduleTimeNanos(startTime) }.getOrNull() ?: return null
    val endNanos = runCatching { scheduleTimeNanos(endTime) }.getOrNull() ?: return null
    val localStart = date.atStartOfDay().plusNanos(startNanos)
    val localEnd = date.atStartOfDay().plusDays(if (endsNextDay) 1 else 0).plusNanos(endNanos)
    val start = localStart.atZone(zone)
    var end = localEnd.atZone(zone)
    // Inside the hour a clock change skips, both ends land on the same instant and the activity
    // vanished that day: keep its length from the moved start instead.
    if (!start.isBefore(end) && localStart.isBefore(localEnd)) end = start.plus(java.time.Duration.between(localStart, localEnd))
    return ScheduleWindow(start, end).takeIf { it.start.isBefore(it.end) }
}
