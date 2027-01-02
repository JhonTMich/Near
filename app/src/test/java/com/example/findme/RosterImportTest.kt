package com.example.findme

import com.example.findme.data.model.ScheduleDto
import com.example.findme.domain.model.PdfTextReader
import com.example.findme.domain.model.Roster
import com.example.findme.domain.model.RosterImport
import com.example.findme.domain.model.RosterShift
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The rosters here are made up; a real one holds other people's names and must not enter the repository. */
class RosterImportTest {
    private val january = YearMonth.of(2027, 1)
    private val day = RosterShift("07:00", "19:00")
    private val night = RosterShift("19:00", "07:00")
    private val shifts = mapOf("1" to day, "2" to night)
    private val letters = "LMMJVSD"

    private fun codes(pattern: String) = List(31) { pattern.split(' ').let { codes -> codes[it % codes.size] } }
    private val ana = codes("1 1 D 2 2 D D")
    private val luis = codes("D V JP2 DM1 1 2 D")

    private fun text(x: Double, y: Double, raw: String) = "q BT /F1 9 Tf 1 0 0 1 $x $y Tm [$raw] TJ ET Q\n"
    private fun cells(y: Double, values: List<String>) = values.mapIndexed { index, value ->
        // Centred in its column, as a spreadsheet does.
        text(305.7 + index * 23.2 - value.length * 2.7, y, "($value)")
    }.joinToString("")
    private fun week(month: YearMonth) = (1..month.lengthOfMonth()).map { letters[month.atDay(it).dayOfWeek.value - 1].toString() }

    private fun page(month: String = "Ene-27", week: List<String> = week(january), days: Int = 31,
                     rows: List<Pair<String, List<String>>> = listOf("(QUISPE ROJAS, ANA EL)8(IZAB)5(ETH)" to ana, "(D\\315AZ SOTO, LUIS \\(MP\\))" to luis),
                     extra: String = "") =
        text(635.0, 613.0, "($month)") + "q BT /F1 20 Tf 1 0 0 1 125 603 Tm [(SEDE PER)2(\\332)] TJ ET Q\n" +
            cells(597.0, (1..days).map(Int::toString)) + text(46.0, 583.0, "(ITEM)") + text(160.0, 583.0, "(CAJEROS)") + cells(583.0, week) +
            rows.mapIndexed { index, (name, codes) ->
                val y = 569.0 - index * 14
                text(58.0, y, "(${index + 1})") + text(80.0, y + .2, name) + cells(y, codes)
            }.joinToString("") + extra

    private fun pdf(content: String): ByteArray {
        val packed = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(content.toByteArray(Charsets.ISO_8859_1)) } }.toByteArray()
        val head = "%PDF-1.7\n1 0 obj\n<</Type/Catalog/Pages 2 0 R>>\nendobj\n2 0 obj\n<</Type/Pages/Kids[3 0 R]/Count 1/Resources<</Font<</F1 5 0 R>>>>>>\nendobj\n" +
            "3 0 obj\n<</Type/Page/Parent 2 0 R/Contents 4 0 R>>\nendobj\n" +
            "5 0 obj\n<</Type/Font/Subtype/TrueType/Encoding/WinAnsiEncoding>>\nendobj\n4 0 obj\n<</Filter/FlateDecode/Length ${packed.size}>>\nstream\n"
        return head.toByteArray(Charsets.ISO_8859_1) + packed + "\nendstream\nendobj\n%%EOF".toByteArray()
    }
    private fun roster(content: String) = RosterImport.parse(PdfTextReader.read(pdf(content)))
    private fun problem(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { block() }.message.orEmpty()

    @Test fun readsEveryDayOfEachPerson() {
        val roster = roster(page())
        assertEquals(january, roster.month)
        assertEquals("SEDE PERÚ", roster.place)
        assertEquals(listOf("QUISPE ROJAS, ANA ELIZABETH", "DÍAZ SOTO, LUIS (MP)"), roster.people.map { it.name })
        assertEquals(ana, roster.people[0].codes)
        assertEquals(luis, roster.people[1].codes)
        assertEquals(0, roster.incomplete)
        assertNull(roster.totalsMatch)
    }

    @Test fun aRowWithAMissingDayCannotBeChosen() {
        val gap = text(80.0, 400.0, "(PEREZ, EVA)") + cells(400.0, ana.dropLast(1))
        val roster = roster(page(extra = gap))
        assertEquals(2, roster.people.size)
        assertEquals(1, roster.incomplete)
    }

    @Test fun theTotalsOfTheSheetCheckTheReading() {
        fun totals(change: Int) = text(80.0, 400.0, "(Turno 1 \\(d\\355a\\))") +
            cells(400.0, ana.indices.map { i -> (listOf(ana, luis).count { it[i] == "1" } + if (i == 9) change else 0).toString() })
        assertEquals(true, roster(page(extra = totals(0))).totalsMatch)
        assertEquals(false, roster(page(extra = totals(1))).totalsMatch)
        assertEquals(2, roster(page(extra = totals(0))).people.size)
    }

    @Test fun rejectsWhatDoesNotAddUp() {
        assertTrue(problem { roster(page(week = week(YearMonth.of(2027, 3)))) }.contains("días de la semana"))
        assertTrue(problem { roster(page(month = "Abr-27")) }.contains("31 días"))
        assertTrue(problem { roster(page(month = "Rol")) }.contains("el mes"))
        assertTrue(problem { roster("") }.contains("no tiene texto"))
        assertTrue(problem { roster(text(10.0, 10.0, "(Hola)")) }.contains("tabla"))
        assertTrue(problem { PdfTextReader.read("BEGIN:VCALENDAR".toByteArray()) }.contains("no es un PDF"))
        assertTrue(problem { PdfTextReader.read("%PDF-1.7\ntrailer <</Encrypt 9 0 R>>".toByteArray()) }.contains("protegido"))
    }

    @Test fun understandsOtherWaysToWriteTheMonth() {
        listOf("ENERO 2027", "Enero de 2027", "ene/27", "Rol de turnos - Enero del 2027").forEach {
            assertEquals(it, january, roster(page(month = it)).month)
        }
        val september = YearMonth.of(2027, 9)
        listOf("Set-27", "Sep-27", "Setiembre 2027").forEach {
            assertEquals(it, september, roster(page(month = it, week = week(september), days = 30,
                rows = listOf("(QUISPE, ANA)" to ana.take(30)))).month)
        }
    }

    @Test fun remembersThePersonDespiteSmallChanges() {
        val roster = roster(page())
        assertEquals(roster.people[1], RosterImport.findPerson(roster, "Diaz Soto Luis (MP)"))
        assertNull(RosterImport.findPerson(roster, "Otra Persona"))
        assertNull(RosterImport.findPerson(roster, ""))
    }

    private fun activities(codes: List<String>, owner: String = "me") = RosterImport.activities(january, codes, shifts, "Trabajo", "Norte", owner)
    private fun saved(rows: List<ScheduleDto>) = rows.map { it.copy(startTime = it.startTime + ":00", endTime = it.endTime + ":00") }
    private val first: LocalDate = january.atDay(1)

    @Test fun eachShiftBecomesAnActivityOnItsDate() {
        val rows = activities(ana)
        assertEquals(ana.count { it != "D" }, rows.size)
        assertEquals("2027-01-01", rows[0].oneOffDate)
        assertEquals(5, rows[0].dayOfWeek)
        assertFalse(rows[0].endsNextDay)
        val firstNight = rows.first { it.oneOffDate == "2027-01-04" }
        assertEquals("19:00", firstNight.startTime)
        assertTrue(firstNight.endsNextDay)
        assertTrue(rows.map { it.id }.intersect(activities(ana, "other").map { it.id }.toSet()).isEmpty())
    }

    @Test fun importingTheSameRosterAgainChangesNothing() {
        val plan = RosterImport.plan(saved(activities(ana)), january, activities(ana), "me", first)
        assertTrue(plan.isEmpty)
        assertEquals(activities(ana).size, plan.unchanged)
    }

    @Test fun aCorrectedRosterRemovesTheShiftsThatAreGone() {
        val corrected = ana.toMutableList().also { it[0] = "D"; it[1] = "2"; it[2] = "1" }
        // Day 2's new night ends when day 3's day shift starts.
        val plan = RosterImport.plan(saved(activities(ana)), january, activities(corrected), "me", first)
        assertEquals(listOf("2027-01-02", "2027-01-03"), plan.save.map { it.oneOffDate })
        assertEquals(1, plan.removed)
        assertEquals(listOf(activities(ana)[0].id), plan.removeAfter)
        assertTrue(plan.removeBefore.isEmpty())
    }

    @Test fun anOldShiftInTheWayIsRemovedFirst() {
        val long = mapOf("1" to RosterShift("06:00", "18:00"), "2" to RosterShift("19:00", "08:00"))
        fun rows(vararg codes: String) = RosterImport.activities(january, codes.toList() + List(31 - codes.size) { "D" }, long, "Trabajo", "", "me")
        val plan = RosterImport.plan(saved(rows("2", "D")), january, rows("D", "1"), "me", first)
        assertEquals(rows("2").map { it.id }, plan.removeBefore)
        assertEquals(1, plan.save.size)
    }

    @Test fun pastDaysAndOtherActivitiesAreKept() {
        val class5 = ScheduleDto("class", "me", 2, "08:00", "10:00", "Clase", "", oneOffDate = "2027-01-12")
        val busy = List(31) { "1" }
        val plan = RosterImport.plan(listOf(class5) + saved(activities(List(31) { "2" }).take(5)), january, activities(busy), "me", january.atDay(10))
        assertEquals("2027-01-10", plan.save.first().oneOffDate)
        assertEquals(21, plan.save.size)
        assertEquals("2027-01-12" to "class", plan.clashes.single().let { it.first.oneOffDate to it.second.id })
        assertTrue(plan.removeBefore.isEmpty() && plan.removeAfter.isEmpty())
    }

    /** Checks a real file kept outside the repository: NEAR_ROSTER_PDF=path ./gradlew testDebugUnitTest */
    @Test fun aRealRosterIsReadInFull() {
        val path = System.getenv("NEAR_ROSTER_PDF")
        assumeTrue(path != null)
        val roster: Roster = RosterImport.parse(PdfTextReader.read(File(path!!).readBytes()))
        println("ROSTER ${roster.month} place=${roster.place} people=${roster.people.size} incomplete=${roster.incomplete} " +
            "totals=${roster.totalsMatch} codes=${roster.people.flatMap { it.codes }.toSortedSet()} " +
            "names=${roster.people.map { it.name.length }} first=${roster.people[0].codes.joinToString("")}")
        assertEquals(0, roster.incomplete)
        assertNotEquals(false, roster.totalsMatch)
    }
}
