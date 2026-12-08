package com.example.findme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.findme.data.repository.AppRelease
import com.example.findme.data.repository.ReleaseApk
import com.example.findme.domain.model.ReleaseNotes
import com.example.findme.ui.components.AppUpdateDialog
import com.example.findme.ui.screen.UpdateState
import com.example.findme.data.local.AppTheme
import com.example.findme.ui.theme.NearTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

class AppUpdateDialogUiTest {
    @get:Rule val compose = createComposeRule()
    private val notes = ReleaseNotes.plain(
        "- Tu lugar detectado se actualiza al momento y, al guardar un lugar, el formulario se cierra para confirmar que quedó guardado.\n" +
        "- Si algo falla al iniciar sesión, el error aparece junto al botón Entrar, con una pequeña sacudida.\n" +
        "- Recibes un aviso cuando alguien te pide sincronizar o aprueba tu solicitud, y ves las propuestas de planes.\n" +
        "- Puedes cancelar un plan aceptado desde Personas u Horario: se quitan las actividades de ambos.")
    private val state = UpdateState(release = AppRelease("v1.9.5", ReleaseApk("Near.apk", "", 1, ""), notes),
        message = "Hay una actualización de Near disponible.", showDialog = true)

    private fun screenshot(name: String) {
        compose.waitForIdle()
        TestScreenshots.save(name, compose.onAllNodes(isDialog()).onFirst().captureToImage().asAndroidBitmap())
    }

    @Test fun showsShortNewsThatOpenOnATap() {
        compose.setContent { NearTheme { AppUpdateDialog(state, {}, {}, {}) } }
        compose.onNodeWithText("Near 1.9.5").assertIsDisplayed()
        compose.onNodeWithText("4 novedades").assertIsDisplayed()
        compose.onNodeWithText("Ver 1 más").assertIsDisplayed()
        compose.onNodeWithText("Al guardar un lugar", substring = true).assertDoesNotExist()
        screenshot("update-dialog-dark")
        compose.onNodeWithText("Tu lugar detectado se actualiza al momento").performClick()
        compose.onNodeWithText("Al guardar un lugar", substring = true).assertIsDisplayed()
        screenshot("update-dialog-open")
    }

    @Test fun revealsMoreNewsAndKeepsUpdateActionsVisible() {
        compose.setContent { NearTheme { AppUpdateDialog(state, {}, {}, {}) } }
        val more = hasText("Ver 1 más")
        val lastNews = hasText("Puedes cancelar un plan aceptado desde Personas u Horario")
        val newsList = compose.onNode(hasScrollToIndexAction())
        val originalActions = compose.onNodeWithText("Más tarde").fetchSemanticsNode().boundsInRoot
        newsList.performScrollToNode(more)
        compose.onNode(more).performClick()
        newsList.performScrollToNode(lastNews)
        compose.onNode(lastNews).assertIsDisplayed().performClick()
        newsList.performScrollToNode(hasText("Se quitan las actividades de ambos"))
        compose.onNodeWithText("Se quitan las actividades de ambos").assertIsDisplayed()
        compose.onNodeWithText("Actualizar ahora").assertIsDisplayed()
        compose.onNodeWithText("Más tarde").assertIsDisplayed()
        assertEquals(originalActions, compose.onNodeWithText("Más tarde").fetchSemanticsNode().boundsInRoot)
    }

    @Test fun expandingAndCollapsingADetailKeepsTheDialogAndButtonsInPlace() {
        val headline = "Los widgets se actualizan"
        val detail = "Los estados cambian al comenzar o terminar una actividad, incluso sin conexión"
        val release = requireNotNull(state.release).copy(notes = ReleaseNotes.plain("- $headline: $detail."))
        compose.setContent { NearTheme { AppUpdateDialog(state.copy(release = release), {}, {}, {}) } }

        val dialog = compose.onNode(isDialog())
        val header = compose.onNodeWithText("Near 1.9.5")
        val update = compose.onNodeWithText("Actualizar ahora")
        val later = compose.onNodeWithText("Más tarde")
        val fixedNodes = listOf(dialog, header, update, later, compose.onNode(hasScrollToIndexAction()))
        val initialBounds = fixedNodes.map { it.fetchSemanticsNode().boundsInRoot }
        val note = compose.onNodeWithText(headline)

        note.performClick()
        compose.onNodeWithText(detail).assertIsDisplayed()
        assertEquals(initialBounds, fixedNodes.map { it.fetchSemanticsNode().boundsInRoot })

        note.performClick()
        compose.onNodeWithText(detail).assertDoesNotExist()
        assertEquals(initialBounds, fixedNodes.map { it.fetchSemanticsNode().boundsInRoot })
    }

    @Test fun lightThemeAndDownload() {
        var current by androidx.compose.runtime.mutableStateOf(state)
        compose.setContent { NearTheme(AppTheme.Light) { AppUpdateDialog(current, {}, {}, {}) } }
        screenshot("update-dialog-light")
        current = state.copy(downloading = true, progress = .42f)
        compose.onNodeWithText("42%").assertIsDisplayed()
        screenshot("update-dialog-download")
    }
}
