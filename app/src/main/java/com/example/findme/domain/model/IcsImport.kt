package com.example.findme.domain.model

import com.example.findme.data.model.ScheduleDto
import com.example.findme.data.model.ScheduleException
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** One event of a calendar file that Near can turn into an activity, in the account's zone. */
data class IcsCandidate(
    val uid: String,
    val title: String,
    val location: String,
    /** Weekdays (1 = Monday) of a weekly event; empty for a one-off event. */
    val days: List<Int>,
    /** The date of a one-off event. */
    val date: LocalDate?,
    val start: String,
    val end: String,
    val endsNextDay: Boolean,
    val dates: List<IcsOccurrence> = emptyList(),
    val exceptions: Map<LocalDate, ScheduleException> = emptyMap()
) {
    val weekly: Boolean get() = days.isNotEmpty()

    /** Same ids when the same file is imported again, so it updates instead of duplicating. */
    fun toSchedules(category: String): List<ScheduleDto> =
        if (weekly) days.map { day ->
            ScheduleDto(idFor(day.toString()), dayOfWeek = day,
                startTime = start, endTime = end, title = title, location = location, category = category,
                endsNextDay = endsNextDay, occurrenceExceptions = exceptions
                    .filterKeys { it.dayOfWeek.value == day }.mapKeys { it.key.toString() })
        } else dates.ifEmpty { listOf(IcsOccurrence(requireNotNull(date), start, end, endsNextDay)) }.map { occurrence ->
            ScheduleDto(idFor(occurrence.originalDate.toString()), dayOfWeek = occurrence.date.dayOfWeek.value,
                startTime = occurrence.start, endTime = occurrence.end,
                title = occurrence.title ?: title, location = occurrence.location ?: location,
                category = category, endsNextDay = occurrence.endsNextDay, oneOffDate = occurrence.date.toString())
        }

    private fun idFor(key: String) = UUID.nameUUIDFromBytes("ics:$uid:$key".toByteArray(Charsets.UTF_8)).toString()
}

data class IcsOccurrence(
    val date: LocalDate,
    val start: String,
    val end: String,
    val endsNextDay: Boolean,
    val originalDate: LocalDate = date,
    val title: String? = null,
    val location: String? = null
)

data class IcsResult(val candidates: List<IcsCandidate>, val skipped: Int)

/**
 * Reads iCalendar (.ics) files as exported by Google Calendar, Outlook or a university portal.
 * Timed daily/weekly events may include BYDAY, COUNT, UNTIL and cancellations.
 * Finite series are imported as dated occurrences within the same one-year horizon as manual entries.
 */
object IcsImport {
    const val MAX_EVENTS = 100
    const val MAX_ACTIVITIES = 200
    const val MAX_BYTES = 1_000_000
    private val dateTime = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.ROOT)
    private val date = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT)
    private val hour = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    private val byDay = mapOf("MO" to 1, "TU" to 2, "WE" to 3, "TH" to 4, "FR" to 5, "SA" to 6, "SU" to 7)

    private data class Property(val name: String, val params: Map<String, String>, val value: String)

    private fun unfold(text: String): List<String> {
        val lines = mutableListOf<String>()
        text.replace("\r\n", "\n").replace('\r', '\n').split('\n').forEach { line ->
            if ((line.startsWith(" ") || line.startsWith("\t")) && lines.isNotEmpty()) lines[lines.lastIndex] += line.substring(1)
            else lines += line
        }
        return lines
    }

    private fun property(line: String): Property? {
        val colon = line.indexOf(':').takeIf { it > 0 } ?: return null
        val head = line.substring(0, colon).split(';')
        val params = head.drop(1).mapNotNull { part ->
            part.split('=', limit = 2).takeIf { it.size == 2 }?.let { (key, value) -> key.uppercase() to value.trim('"') }
        }.toMap()
        return Property(head.first().uppercase(), params, line.substring(colon + 1))
    }

    private fun text(value: String) = value.replace("\\n", " ").replace("\\N", " ").replace("\\,", ",")
        .replace("\\;", ";").replace("\\\\", "\\").trim()

    /** Null for all-day values and anything unreadable. */
    private fun instant(property: Property, zone: ZoneId): ZonedDateTime? {
        if (property.params["VALUE"]?.uppercase() == "DATE" || property.value.length == 8) return null
        val value = property.value.trim()
        return runCatching {
            when {
                value.endsWith("Z") -> LocalDateTime.parse(value.dropLast(1), dateTime).atZone(ZoneOffset.UTC)
                property.params["TZID"] != null -> LocalDateTime.parse(value, dateTime)
                    .atZone(runCatching { ZoneId.of(property.params.getValue("TZID")) }.getOrDefault(zone))
                else -> LocalDateTime.parse(value, dateTime).atZone(zone)
            }
        }.getOrNull()
    }

    private fun duration(value: String): Duration? = runCatching { Duration.parse(value.trim().replace("P0D", "PT0S")) }.getOrNull()

    fun parse(content: String, zone: ZoneId, today: LocalDate): IcsResult {
        val events = mutableListOf<List<Property>>()
        var event: MutableList<Property>? = null
        for (line in unfold(content)) {
            val trimmed = line.trim()
            when {
                trimmed.equals("BEGIN:VEVENT", ignoreCase = true) -> event = mutableListOf()
                trimmed.equals("END:VEVENT", ignoreCase = true) -> {
                    val properties = event ?: continue
                    event = null
                    events += properties
                }
                event != null -> property(line)?.let { event.add(it) }
            }
        }
        val overrides = events.filter { properties -> properties.any { it.name == "RECURRENCE-ID" } }
            .groupBy { properties -> properties.firstOrNull { it.name == "UID" }?.value?.trim() }
        val candidates = events.asSequence()
            .filterNot { properties -> properties.any { it.name == "RECURRENCE-ID" } }
            .mapNotNull { properties ->
                val related = overrides[properties.firstOrNull { it.name == "UID" }?.value?.trim()].orEmpty()
                candidate(properties, zone, today, related)
            }.take(MAX_EVENTS).toList()
        val usedOverrides = overrides.entries.filter { (uid, _) -> uid != null && candidates.any { it.uid == uid } }
            .sumOf { it.value.size }
        return IcsResult(candidates, events.size - candidates.size - usedOverrides)
    }

    private fun candidate(properties: List<Property>, zone: ZoneId, today: LocalDate,
                          overrides: List<List<Property>>): IcsCandidate? {
        fun first(name: String) = properties.firstOrNull { it.name == name }
        if (first("STATUS")?.value?.uppercase() == "CANCELLED") return null
        val sourceStart = first("DTSTART")?.let { instant(it, zone) } ?: return null
        val start = sourceStart.withZoneSameInstant(zone)
        val end = first("DTEND")?.let { instant(it, sourceStart.zone) }?.withZoneSameInstant(zone)
            ?: first("DURATION")?.let { duration(it.value) }?.let { start.plus(it) }
            ?: start.plusHours(1)
        val length = Duration.between(start, end)
        if (length <= Duration.ZERO || length > Duration.ofHours(24)) return null
        val endsNextDay = end.toLocalDate().isAfter(start.toLocalDate())
        if (endsNextDay && end.toLocalTime() > start.toLocalTime()) return null
        val title = text(first("SUMMARY")?.value.orEmpty()).ifBlank { "Evento importado" }.take(120)
        val location = text(first("LOCATION")?.value.orEmpty()).take(160)
        val uid = first("UID")?.value?.trim()?.ifBlank { null } ?: "${start.toEpochSecond()}:$title"
        val rule = first("RRULE")?.value?.uppercase()?.split(';')?.mapNotNull { part ->
            part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
        }?.toMap()
        val startText = start.toLocalTime().format(hour)
        val endText = end.toLocalTime().format(hour)
        if (rule == null) {
            val day = start.toLocalDate()
            if (day.isBefore(today) || day.isAfter(today.plusDays(366))) return null
            return IcsCandidate(uid, title, location, emptyList(), day, startText, endText, endsNextDay)
        }
        if ((rule["INTERVAL"] ?: "1") != "1" || first("RDATE") != null ||
            rule.keys.any { it !in setOf("FREQ", "INTERVAL", "BYDAY", "COUNT", "UNTIL", "WKST") }) return null
        val sourceDays = rule["BYDAY"]?.split(',')?.map { byDay[it] ?: return null }?.toSortedSet()
            ?: when (rule["FREQ"]) {
                "WEEKLY" -> sortedSetOf(sourceStart.dayOfWeek.value)
                "DAILY" -> DayOfWeek.entries.map { it.value }.toSortedSet()
                else -> return null
            }
        if (rule["FREQ"] !in setOf("WEEKLY", "DAILY") || sourceStart.dayOfWeek.value !in sourceDays) return null

        val excluded = properties.filter { it.name == "EXDATE" }.flatMap { property ->
            property.value.split(',').map { value ->
                instant(property.copy(value = value), sourceStart.zone)?.toInstant() ?: return null
            }
        }.toMutableSet()
        val moved = mutableMapOf<Instant, IcsOccurrence>()
        for (override in overrides) {
            fun field(name: String) = override.firstOrNull { it.name == name }
            val original = override.first { it.name == "RECURRENCE-ID" }
            if ("RANGE" in original.params) return null
            val originalAt = instant(original, sourceStart.zone)?.toInstant() ?: return null
            if (field("STATUS")?.value.equals("CANCELLED", ignoreCase = true)) {
                excluded += originalAt
                moved.remove(originalAt)
                continue
            }
            val newStart = field("DTSTART")?.let { instant(it, sourceStart.zone) }?.withZoneSameInstant(zone) ?: return null
            val newEnd = field("DTEND")?.let { instant(it, newStart.zone) }?.withZoneSameInstant(zone)
                ?: newStart.plus(field("DURATION")?.let { duration(it.value) } ?: length)
            val newLength = Duration.between(newStart, newEnd)
            val overnight = newEnd.toLocalDate().isAfter(newStart.toLocalDate())
            if (newLength <= Duration.ZERO || newLength > Duration.ofHours(24) ||
                (overnight && newEnd.toLocalTime() > newStart.toLocalTime())) return null
            moved[originalAt] = IcsOccurrence(newStart.toLocalDate(), newStart.toLocalTime().format(hour),
                newEnd.toLocalTime().format(hour), overnight, originalAt.atZone(zone).toLocalDate(),
                field("SUMMARY")?.let { text(it.value).ifBlank { title }.take(120) },
                field("LOCATION")?.let { text(it.value).take(160) })
        }

        val count = rule["COUNT"]?.let { it.toIntOrNull()?.takeIf { count -> count > 0 } ?: return null }
        val until = rule["UNTIL"]?.let {
            if (it.length == 8) runCatching { LocalDate.parse(it, date).plusDays(1)
                .atStartOfDay(sourceStart.zone).toInstant().minusNanos(1) }.getOrNull() ?: return null
            else instant(Property("UNTIL", emptyMap(), it), sourceStart.zone)?.toInstant() ?: return null
        }
        if (count != null && until != null) return null
        val lastDate = today.plusDays(366)
        val sourceDate = sourceStart.toLocalDate()
        fun precedingOccurrences(day: LocalDate): Long {
            val elapsed = java.time.temporal.ChronoUnit.DAYS.between(sourceDate, day)
            return elapsed / 7 * sourceDays.size +
                (0L until elapsed % 7).count { sourceDate.plusDays(it).dayOfWeek.value in sourceDays }
        }
        if (moved.keys.any { original ->
                val local = original.atZone(sourceStart.zone)
                local.isBefore(sourceStart) || local.dayOfWeek.value !in sourceDays ||
                    local.toLocalTime() != sourceStart.toLocalTime() ||
                    (until != null && original.isAfter(until)) ||
                    (count != null && precedingOccurrences(local.toLocalDate()) >= count)
            }) return null

        // Bounded series become dated activities so the final occurrence and DST are preserved.
        // A future start also needs explicit dates because Near's weekly activities start immediately.
        if (until != null || count != null || start.toLocalDate().isAfter(today.plusDays(6))) {
            val firstDate = maxOf(sourceDate, today.minusDays(1))
            var ordinal = precedingOccurrences(firstDate)
            val occurrences = generateSequence(firstDate) { it.plusDays(1) }
                .takeWhile { !it.isAfter(lastDate.plusDays(1)) }
                .filter { it.dayOfWeek.value in sourceDays }
                .map { it.atTime(sourceStart.toLocalTime()).atZone(sourceStart.zone) }
                .takeWhile { (count == null || ordinal++ < count) && (until == null || !it.toInstant().isAfter(until)) }
                .filterNot { it.toInstant() in excluded || it.toInstant() in moved }
                .map { occurrence ->
                    val local = occurrence.withZoneSameInstant(zone)
                    val finish = local.plus(length)
                    IcsOccurrence(local.toLocalDate(), local.toLocalTime().format(hour), finish.toLocalTime().format(hour),
                        finish.toLocalDate().isAfter(local.toLocalDate()))
                }
                .toList().plus(moved.values).filter { it.date in today..lastDate }
                .sortedWith(compareBy(IcsOccurrence::date, IcsOccurrence::start))
            if (occurrences.isEmpty() || occurrences.size > MAX_ACTIVITIES) return null
            return IcsCandidate(uid, title, location, emptyList(), null, startText, endText, endsNextDay, occurrences)
        }
        val dayShift = java.time.temporal.ChronoUnit.DAYS.between(sourceStart.toLocalDate(), start.toLocalDate()).toInt()
        val days = sourceDays.map { Math.floorMod(it - 1 + dayShift, 7) + 1 }.sorted()
        val exceptions = excluded.map { it.atZone(zone).toLocalDate() }
            .filter { it in today..lastDate && it.dayOfWeek.value in days }
            .associateWith { ScheduleException(cancelled = true) }.toMutableMap()
        for (move in moved.values) {
            if (move.originalDate !in today..lastDate && move.date !in today..lastDate) continue
            if (move.originalDate !in today..lastDate || move.date !in today..lastDate ||
                move.originalDate.dayOfWeek.value !in days ||
                (move.title != null && move.title != title) || (move.location != null && move.location != location)) return null
            exceptions[move.originalDate] = ScheduleException(date = move.date.toString(), startTime = move.start,
                endTime = move.end, endsNextDay = move.endsNextDay)
        }
        if (exceptions.keys.groupingBy { it.dayOfWeek }.eachCount().values.any { it > 32 }) return null
        return IcsCandidate(uid, title, location, days, null, startText, endText, endsNextDay, exceptions = exceptions)
    }
}
