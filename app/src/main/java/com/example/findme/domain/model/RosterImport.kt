package com.example.findme.domain.model

import com.example.findme.data.model.ScheduleDto
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/** One person's row: the code of every day of the month, the first one at index 0. */
data class RosterPerson(val name: String, val codes: List<String>)

/** The hours behind a code of the roster ("HH:mm"); it finishes the next day when the end is not after the start. */
data class RosterShift(val start: String, val end: String) {
    val endsNextDay: Boolean get() = LocalTime.parse(end) <= LocalTime.parse(start)
}

data class Roster(
    val month: YearMonth,
    /** What the sheet says above the table, such as the workplace. */
    val place: String,
    val people: List<RosterPerson>,
    /** Rows with a name whose days could not all be read, so nobody can choose them. */
    val incomplete: Int,
    /** Whether the "Turno N" totals of the sheet agree with what was read; null if it has none. */
    val totalsMatch: Boolean?
)

/**
 * Reads a monthly shift roster: one row per person and one column per day, each cell with the code of a shift.
 * Every cell is matched to its day by position, and a row counts only when all its days were read: a shift on
 * the wrong day is worse than no import.
 */
object RosterImport {
    /** Codes that mean no work unless the person says otherwise: "descanso" and "vacaciones". */
    val FREE_CODES = setOf("D", "V")
    private const val LINE = 3.0
    private val months = listOf("ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "se[pt]", "oct", "nov", "dic")
    private val monthName = Regex("\\b(${months.joinToString("|")})[a-z]*\\.?\\s*(?:-|/|del?\\b)?\\s*(\\d{4}|\\d{2})\\b")
    private val total = Regex("^turno\\s+(\\S+)")
    private val weekdays = listOf(setOf("L"), setOf("M"), setOf("M", "X"), setOf("J"), setOf("V"), setOf("S"), setOf("D"))

    private class Header(val centers: List<Double>) {
        private val pitch = (centers.last() - centers.first()) / (centers.size - 1)
        val left = centers.first() - pitch * .6

        /** The text of each day, or null if any is missing, doubled or between two columns. */
        fun cells(row: List<PdfText>): List<String>? {
            val cells = arrayOfNulls<String>(centers.size)
            for (piece in row.filter { it.center > left }) {
                val day = centers.indices.minBy { abs(centers[it] - piece.center) }
                if (abs(centers[day] - piece.center) > pitch * .45) {
                    if (piece.center > centers.last() + pitch * .5) continue // A column after the last day.
                    return null
                }
                if (cells[day] != null) return null
                cells[day] = piece.text.trim().uppercase(Locale.ROOT)
            }
            return cells.filterNotNull().takeIf { it.size == cells.size }
        }
    }

    fun parse(pages: List<List<PdfText>>): Roster {
        require(pages.any { page -> page.any { it.text.isNotBlank() } }) {
            "El PDF no tiene texto: parece una foto o un escaneo. Pide el archivo original."
        }
        var header: Header? = null
        val titles = mutableListOf<PdfText>()
        val people = mutableListOf<RosterPerson>()
        val totals = mutableMapOf<String, List<Int>>()
        val weekdayRows = mutableListOf<List<String>>()
        val monthsFound = mutableSetOf<YearMonth>()
        var incomplete = 0
        pages.forEach { page ->
            var justAfterHeader = false
            lines(page).forEach { row ->
                val found = header(row)
                if (found != null) {
                    if (header != null && header?.centers?.size != found.centers.size) throw different()
                    header = found
                    justAfterHeader = true
                    return@forEach
                }
                row.forEach { piece -> month(piece.text)?.let { monthsFound += it } }
                val columns = header
                if (columns == null) { titles += row; return@forEach }
                val cells = columns.cells(row)
                if (justAfterHeader) {
                    justAfterHeader = false
                    if (cells != null && "L" in cells && "J" in cells) { weekdayRows += cells; return@forEach }
                }
                val name = row.filter { it.center <= columns.left && it.text.any(Char::isLetter) }
                    .joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim()
                if (name.isEmpty()) return@forEach
                val code = total.find(plain(name))?.groupValues?.get(1)
                when {
                    code != null -> cells?.map { it.toIntOrNull() ?: return@forEach }?.let { totals[code.uppercase(Locale.ROOT)] = it }
                    plain(name).startsWith("total") -> Unit
                    cells != null -> people += RosterPerson(name, cells)
                    row.any { it.center > columns.left && it.text.isNotBlank() } && month(row.last().text) == null -> incomplete++
                }
            }
        }
        val days = requireNotNull(header) { "No encuentro una tabla con los días del mes en el PDF." }.centers.size
        val month = requireNotNull(monthsFound.singleOrNull()) {
            if (monthsFound.isEmpty()) "No encuentro el mes y el año del rol en el PDF." else "El PDF mezcla varios meses. Importa uno a la vez."
        }
        require(month.lengthOfMonth() == days) { "El rol tiene $days días, pero ese mes tiene ${month.lengthOfMonth()}." }
        require(weekdayRows.all { row -> row.indices.all { row[it] in weekdays[month.atDay(it + 1).dayOfWeek.value - 1] } }) {
            "Los días de la semana del rol no corresponden al mes que indica."
        }
        require(people.isNotEmpty()) { "No pude leer ninguna fila completa de la tabla." }
        return Roster(month, titles.filter { month(it.text) == null && it.text.any(Char::isLetter) }
            .maxByOrNull { it.size }?.text?.trim().orEmpty().take(160), people.toList(), incomplete,
            if (totals.isEmpty()) null else totals.all { (code, counts) ->
                counts.indices.all { day -> people.count { it.codes[day] == code } == counts[day] }
            })
    }

    private fun different() = IllegalArgumentException("El PDF mezcla tablas de meses distintos. Importa uno a la vez.")

    /** The page's text grouped in rows from top to bottom, each from left to right. */
    private fun lines(page: List<PdfText>): List<List<PdfText>> {
        val rows = mutableListOf<MutableList<PdfText>>()
        page.filter { it.text.isNotBlank() }.sortedByDescending { it.y }.forEach { piece ->
            if (rows.isNotEmpty() && rows.last().first().y - piece.y <= LINE) rows.last() += piece else rows += mutableListOf(piece)
        }
        return rows.map { row -> row.sortedBy { it.x } }
    }

    private fun header(row: List<PdfText>): Header? {
        val numbers = row.filter { it.text.trim().toIntOrNull() != null }
        if (numbers.size !in 28..31 || numbers.indices.any { numbers[it].text.trim().toInt() != it + 1 }) return null
        return Header(numbers.map { it.center })
    }

    private fun month(text: String): YearMonth? = monthName.find(plain(text))?.let { match ->
        val number = months.indexOfFirst { Regex(it).matchesAt(match.groupValues[1], 0) } + 1
        YearMonth.of(match.groupValues[2].toInt().let { if (it < 100) 2000 + it else it }, number)
    }

    private fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT).trim()

    /** Finds the row chosen last month, even if accents, commas or spacing changed. */
    fun findPerson(roster: Roster, name: String): RosterPerson? {
        fun key(value: String) = plain(value).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        return key(name).takeIf { it.isNotEmpty() }?.let { wanted -> roster.people.singleOrNull { key(it.name) == wanted } }
    }

    private fun idFor(ownerId: String, date: LocalDate) =
        UUID.nameUUIDFromBytes("roster:$ownerId:$date".toByteArray(Charsets.UTF_8)).toString()

    /** One activity per working day. Codes without a shift are days off. The id depends only on the account and date. */
    fun activities(month: YearMonth, codes: List<String>, shifts: Map<String, RosterShift>, title: String,
                   location: String, ownerId: String): List<ScheduleDto> = codes.mapIndexedNotNull { index, code ->
        val shift = shifts[code] ?: return@mapIndexedNotNull null
        val date = month.atDay(index + 1)
        ScheduleDto(idFor(ownerId, date), ownerId, date.dayOfWeek.value, shift.start, shift.end, title.trim(), location.trim(),
            category = "work", endsNextDay = shift.endsNextDay, oneOffDate = date.toString())
    }

    /**
     * What has to change so the month matches [activities], from [today] on. The days already gone are kept as
     * they are, and a shift imported before that is no longer in the roster is removed.
     */
    fun plan(existing: List<ScheduleDto>, month: YearMonth, activities: List<ScheduleDto>, ownerId: String, today: LocalDate): RosterPlan {
        val dates = (1..month.lengthOfMonth()).map(month::atDay).filterNot { it.isBefore(today) }
        val ids = dates.mapTo(mutableSetOf()) { idFor(ownerId, it) }
        val (before, others) = existing.partition { it.id in ids }
        val wanted = activities.filter { it.id in ids }
        val kept = wanted.filter { new -> before.any { it.sameShift(new) } }
        val changed = wanted - kept.toSet()
        val save = mutableListOf<ScheduleDto>()
        val clashes = mutableListOf<Pair<ScheduleDto, ScheduleDto>>()
        // Also against each other: with long hours a night can reach the next day's shift, and the server
        // rejects the whole month if a single pair overlaps.
        changed.forEach { new ->
            val clash = findScheduleConflict(others + kept + save, new)
            if (clash == null) save += new else clashes += new to clash
        }
        val savedIds = (save + kept).mapTo(mutableSetOf()) { it.id }
        val gone = before.filter { it.id !in savedIds }
        // The server rejects overlaps row by row, so an old shift in the way of a new one has to go before.
        val blocking = before.filter { old -> kept.none { it.id == old.id } && save.any { it.id != old.id && findScheduleConflict(listOf(old), it) != null } }
        return RosterPlan(save, kept.size, clashes, blocking.map { it.id }, (gone - blocking.toSet()).map { it.id }, gone.size)
    }

    private fun ScheduleDto.sameShift(other: ScheduleDto) = id == other.id && oneOffDate == other.oneOffDate &&
        scheduleTimeNanos(startTime) == scheduleTimeNanos(other.startTime) && scheduleTimeNanos(endTime) == scheduleTimeNanos(other.endTime) &&
        endsNextDay == other.endsNextDay && title == other.title && location == other.location && category == other.category
}

data class RosterPlan(
    val save: List<ScheduleDto>,
    val unchanged: Int,
    /** Shifts left out, each with the activity already on the schedule that it overlaps. */
    val clashes: List<Pair<ScheduleDto, ScheduleDto>>,
    val removeBefore: List<String>,
    val removeAfter: List<String>,
    /** Shifts of a previous import that disappear from the schedule. */
    val removed: Int
) {
    val isEmpty: Boolean get() = save.isEmpty() && removeBefore.isEmpty() && removeAfter.isEmpty()
}
