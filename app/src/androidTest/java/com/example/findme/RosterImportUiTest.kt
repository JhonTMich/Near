package com.example.findme

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.findme.data.local.AccountSettings
import com.example.findme.data.local.PersonalOptions
import com.example.findme.data.model.AccountProfile
import com.example.findme.data.model.ScheduleDto
import com.example.findme.domain.model.PdfTextReader
import com.example.findme.domain.model.Roster
import com.example.findme.domain.model.RosterImport
import com.example.findme.domain.model.RosterPerson
import com.example.findme.ui.screen.account.AccountActions
import com.example.findme.ui.screen.account.AccountState
import com.example.findme.ui.screen.account.RosterImportSheet
import com.example.findme.ui.theme.NearTheme
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RosterImportUiTest {
    @get:Rule val compose = createComposeRule()
    private val month = YearMonth.of(2027, 1)
    private fun codes(vararg pattern: String) = List(31) { pattern[it % pattern.size] }
    private val roster = Roster(month, "Sede Norte", listOf(RosterPerson("QUISPE ROJAS, ANA", codes("1", "1", "2", "2", "D", "D")),
        RosterPerson("DÍAZ SOTO, LUIS", codes("D", "V"))), 0, true)
    private val profile = AccountProfile("me", "Ana", username = "ana")

    private class Recorder : AccountActions {
        var options = PersonalOptions()
        var imported: List<ScheduleDto>? = null
        override fun updateOptions(edit: (PersonalOptions) -> PersonalOptions) { options = edit(options) }
        override fun importRoster(draftId: String, month: YearMonth, activities: List<ScheduleDto>) { imported = activities }
    }

    private fun show(options: PersonalOptions, actions: AccountActions) = compose.setContent { NearTheme {
        RosterImportSheet(roster, AccountState(initializing = false, signedIn = true, profile = profile,
            settings = AccountSettings(options = options)), actions, LocalDate.of(2027, 1, 1)) {}
    } }

    /** The whole screen, because the sheet is drawn in its own window. */
    private fun screenshot(name: String) {
        compose.waitForIdle()
        TestScreenshots.save(name, InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
    }

    @Test fun asksForTheNameAndTheHoursBeforeImporting() {
        val actions = Recorder()
        show(PersonalOptions(), actions)
        compose.onNodeWithText("Elige tu nombre", useUnmergedTree = true).performClick()
        compose.onNodeWithText("QUISPE ROJAS, ANA").performClick()
        // The roster does not say the hours, so nothing can be imported yet.
        compose.onNodeWithText("Importar turnos").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Indica las horas de cada código para continuar.").assertExists()
        compose.runOnIdle { assertNull(actions.imported) }
    }

    @Test fun importsTheRememberedPersonAndHours() {
        val actions = Recorder()
        show(PersonalOptions(rosterName = "Quispe Rojas Ana", rosterShifts = mapOf("1" to "07:00-19:00", "2" to "19:00-07:00")), actions)
        compose.onNodeWithText("Código 1 · 11 días").assertExists()
        screenshot("roster-codes")
        compose.onNodeWithText("Importar 21 turnos").performScrollTo()
        screenshot("roster-month")
        compose.onNodeWithText("Importar 21 turnos").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle {
            val imported = requireNotNull(actions.imported)
            assertEquals(21, imported.size)
            assertEquals("Sede Norte", imported[0].location)
            assertTrue(imported.first { it.oneOffDate == "2027-01-03" }.endsNextDay)
            assertEquals("QUISPE ROJAS, ANA", actions.options.rosterName)
            assertEquals("", actions.options.rosterShifts["D"])
        }
    }

    /** Android writes its PDFs with composite fonts, unlike the spreadsheets covered by the unit tests. */
    @Test fun readsARosterWrittenByAnotherProgram() {
        val document = PdfDocument()
        val page = document.startPage(PdfDocument.PageInfo.Builder(1050, 300, 1).create())
        val left = Paint().apply { textSize = 9f }
        val centred = Paint(left).apply { textAlign = Paint.Align.CENTER }
        fun row(y: Float, name: String, cells: List<String>) {
            page.canvas.drawText(name, 60f, y, left)
            cells.forEachIndexed { index, text -> page.canvas.drawText(text, 300f + index * 23, y, centred) }
        }
        page.canvas.drawText("Sede Norte", 60f, 20f, Paint().apply { textSize = 18f })
        page.canvas.drawText("Enero 2027", 600f, 20f, left)
        row(40f, "CAJEROS", (1..31).map(Int::toString))
        row(55f, "", (1..31).map { "LMMJVSD"[month.atDay(it).dayOfWeek.value - 1].toString() })
        roster.people.forEachIndexed { index, person -> row(70f + index * 15, person.name, person.codes) }
        document.finishPage(page)
        val bytes = ByteArrayOutputStream().also(document::writeTo).toByteArray()
        document.close()
        assertEquals(roster.copy(totalsMatch = null), RosterImport.parse(PdfTextReader.read(bytes)))
    }
}
