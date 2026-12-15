package com.example.findme

import android.content.ContentValues
import android.provider.MediaStore
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.findme.data.local.KindReminder
import com.example.findme.data.local.ReminderKind
import com.example.findme.data.model.*
import com.example.findme.ui.screen.account.*
import com.example.findme.ui.theme.NearTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.ZonedDateTime

class AccountUiTest {
    @get:Rule val compose = createComposeRule()
    private val now = ZonedDateTime.now(java.time.ZoneId.of("America/Lima"))
    private val own = AccountProfile("own", "Michael", username = "jhontmich")
    private val other = AccountProfile("other", "Ana", username = "ana")
    private val schedule = ScheduleDto("activity", "own", now.dayOfWeek.value, "00:00", "23:59", "Proyecto de investigación", "Campus · Aula 201")
    private val quick = QuickMessage("quick", "own", "¿Todo bien?", "¿Todo bien?")
    private val state = AccountState(initializing = false, signedIn = true, profile = own,
        schedules = listOf(schedule), statuses = listOf(StatusOverrideDto(id = "own", userId = "own", isActive = true,
            customLocation = "En camino a casa", expiresAt = now.plusHours(1).toInstant().toString())),
        connections = listOf(PersonConnection("connection", "own", "other")), profiles = listOf(own, other),
        selectedPerson = other, personSchedules = listOf(schedule.copy(userId = "other")), messages = listOf(quick),
        incomingVisibility = mapOf(other.id to ConnectionVisibility(other.id, true, true)),
        peopleSchedulesFresh = true, peopleStatusesFresh = true,
        invitation = ConnectionInvitation("own", "ABCDEFGH", now.plusHours(24).toInstant().toString()))

    private fun show(actions: AccountActions = object : AccountActions {}, snapshot: AccountState = state) {
        compose.setContent { NearTheme { AccountContent(snapshot, actions) } }
    }
    private fun screenshot(name: String, composeOnly: Boolean = false) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        // Capture the whole window, including modal sheets, and retain images after test cleanup.
        val bitmap = if (composeOnly) compose.onRoot().captureToImage().asAndroidBitmap() else requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/NearTests")
        }))
        requireNotNull(context.contentResolver.openOutputStream(uri)).use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun startShowsProgressUntilTheLoginOrAccountIsReady() {
        val snapshot = mutableStateOf(AccountState())
        compose.setContent { NearTheme { AccountContent(snapshot.value, object : AccountActions {}) } }

        compose.onNodeWithText("Abriendo Near…").assertIsDisplayed()
        compose.onNodeWithText("Qué bueno verte.").assertDoesNotExist()

        compose.runOnIdle { snapshot.value = AccountState(initializing = false) }
        compose.onNodeWithText("Abriendo Near…").assertDoesNotExist()
        compose.onNodeWithText("Qué bueno verte.").assertIsDisplayed()

        compose.runOnIdle { snapshot.value = AccountState(initializing = false, signedIn = true) }
        compose.onNodeWithText("Cargando tu perfil…").assertIsDisplayed()

        compose.runOnIdle { snapshot.value = state }
        compose.onNodeWithText("Cargando tu perfil…").assertDoesNotExist()
        compose.onNodeWithTag("near-heading-Hoy").assertIsDisplayed()
    }

    @Test fun brandScreensAcrossNavigationAndAppearance() {
        val morning = schedule.copy(startTime = "09:00", endTime = "11:00")
        val afternoon = schedule.copy(id = "afternoon", startTime = "14:00", endTime = "15:00", title = "Gimnasio")
        val current = mutableStateOf(state.copy(schedules = listOf(morning, afternoon)))
        compose.setContent {
            NearTheme(theme = current.value.settings.theme) {
                AccountContent(current.value, object : AccountActions {
                    override fun setTheme(theme: com.example.findme.data.local.AppTheme) {
                        current.value = current.value.copy(settings = current.value.settings.copy(theme = theme))
                    }
                })
            }
        }
        compose.onNodeWithText("Mi día").performScrollTo().assertIsDisplayed()
        screenshot("brand-my-day", composeOnly = true)
        compose.onNodeWithTag("near-tab-Horario").performClick()
        compose.onNodeWithTag("near-heading-Horario").assertIsDisplayed()
        compose.onNodeWithText("Tiempo libre · hasta 14:00").assertExists()
        screenshot("brand-schedule", composeOnly = true)
        compose.onNodeWithTag("near-tab-Personas").performClick()
        compose.onNodeWithTag("near-heading-Personas").assertIsDisplayed()
        screenshot("brand-people", composeOnly = true)
        compose.onNodeWithText("Perfil").performClick()
        screenshot("brand-profile", composeOnly = true)
        compose.onNodeWithText("Apariencia").performScrollTo()
        compose.onNodeWithText("Claro").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Claro").assertIsSelected()
        screenshot("brand-appearance", composeOnly = true)
        listOf("Hoy", "Horario", "Personas").forEach { tab ->
            compose.onNodeWithTag("near-tab-$tab").performClick()
            compose.onNodeWithTag("near-heading-$tab").assertIsDisplayed()
            screenshot("brand-light-$tab", composeOnly = true)
        }
        current.value = AccountState(initializing = false)
        compose.onNodeWithText("Qué bueno verte.").assertIsDisplayed()
        screenshot("brand-login", composeOnly = true)
    }

    @Test fun addsEditsAndRemovesAReminderFromTheSingleAlarmSection() {
        val current = mutableStateOf(state)
        val work = ReminderKind.WORK_VIRTUAL
        compose.setContent {
            NearTheme {
                AccountContent(current.value, object : AccountActions {
                    override fun setKindReminder(kind: ReminderKind, reminder: KindReminder) {
                        val settings = current.value.settings
                        val rules = if (reminder.minutes > 0) settings.kindReminders + (kind to reminder)
                            else settings.kindReminders - kind
                        current.value = current.value.copy(settings = settings.copy(reminders = true, kindReminders = rules))
                    }
                })
            }
        }

        compose.onNodeWithText("Perfil").performClick()
        compose.onNodeWithText("Alarmas y recordatorios").performScrollTo().performClick()
        compose.onNodeWithText("Agregar alarma").performClick()
        compose.onNodeWithText("Tiempo libre", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Trabajo").performClick()
        compose.onNodeWithText("Remoto").performClick()
        compose.onNodeWithText("30 min antes").performScrollTo().performClick()
        compose.onNodeWithText("Notificación").performScrollTo().performClick()
        compose.onNodeWithText("Guardar alarma").performScrollTo().performClick()
        compose.onNodeWithText("Notificación · 30 min antes").assertIsDisplayed()
        compose.runOnIdle { assertEquals(mapOf(work to KindReminder(30, false)), current.value.settings.kindReminders) }

        compose.onNodeWithText("Agregar alarma").performScrollTo().performClick()
        compose.onNodeWithText("Trabajo").performClick()
        compose.onNodeWithText("Remoto").performClick()
        compose.onNodeWithText("Guardar alarma").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Cancelar").performScrollTo().performClick()

        compose.onNodeWithText("Trabajo remoto").performScrollTo().performClick()
        compose.onNodeWithText("Alarma", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("Guardar alarma").performClick()
        compose.onNodeWithText("Alarma · 30 min antes").assertIsDisplayed()
        compose.onNodeWithText("Trabajo remoto").performClick()
        compose.onNodeWithText("Quitar alarma").performScrollTo().performClick()
        compose.onNodeWithText("Trabajo remoto").assertDoesNotExist()
        compose.runOnIdle { assertTrue(current.value.settings.kindReminders.isEmpty()) }
    }

    @Test fun peopleDistinguishesPrivateEmptyAndStaleSchedules() {
        val snapshot = mutableStateOf(state.copy(personSchedules = emptyList(),
            incomingVisibility = mapOf(other.id to ConnectionVisibility(other.id, false, true))))
        compose.setContent { NearTheme { AccountContent(snapshot.value, object : AccountActions {}) } }
        compose.onNodeWithTag("near-tab-Personas").performClick()
        compose.onNodeWithText("Horario privado").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Sin actividades programadas").assertDoesNotExist()
        compose.runOnIdle {
            snapshot.value = snapshot.value.copy(incomingVisibility = mapOf(other.id to ConnectionVisibility(other.id, true, true)))
        }
        compose.onNodeWithText("Sin actividades programadas").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { snapshot.value = snapshot.value.copy(peopleSchedulesFresh = false) }
        compose.onNodeWithText("Datos desactualizados", substring = false).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Sin actividades programadas").assertDoesNotExist()
    }

    @Test fun todayShowsConnectedPeopleAndRespectsTheStatusesTheyShare() {
        val worker = AccountProfile("worker", "Bruno")
        val student = AccountProfile("student", "Carla")
        val privatePerson = AccountProfile("private", "Diego")
        val outsider = AccountProfile("outsider", "Elena")
        val people = listOf(other, worker, student, privatePerson)
        val start = now.minusHours(1).toLocalDateTime().withSecond(0).withNano(0)
        val end = start.plusHours(2)
        val active = schedule.copy(dayOfWeek = start.dayOfWeek.value, startTime = start.toLocalTime().toString(),
            endTime = end.toLocalTime().toString(), endsNextDay = start.toLocalDate() != end.toLocalDate())
        val snapshot = state.copy(
            profiles = listOf(own, outsider) + people,
            connections = people.map { PersonConnection("link-${it.id}", own.id, it.id) },
            preferences = listOf(ConnectionPreference("link-${other.id}", own.id, nickname = "Ani")),
            selectedPerson = null,
            othersSchedules = listOf(
                active.copy(id = "work", userId = worker.id, category = "work"),
                active.copy(id = "class", userId = student.id),
                active.copy(id = "private-class", userId = privatePerson.id)
            ),
            incomingVisibility = people.associate { it.id to ConnectionVisibility(it.id, it != privatePerson, it != privatePerson) }
        )
        var opened: AccountProfile? = null
        show(object : AccountActions {
            override fun selectPerson(profile: AccountProfile) { opened = profile }
        }, snapshot)
        val row = compose.onNodeWithTag("near-today-people")
        compose.onNodeWithTag("near-heading-Hoy").assertIsDisplayed()
        row.assertIsDisplayed()
        compose.onNode(hasText("Ani") and hasText("Libre")).assertIsDisplayed()
        row.performScrollToKey(worker.id)
        compose.onNode(hasText("Bruno") and hasText("Trabajando")).assertIsDisplayed()
        row.performScrollToKey(student.id)
        val studentStatus = compose.onNode(hasText("Carla") and hasText("Clase"))
        studentStatus.assertIsDisplayed()
        row.performScrollToKey(privatePerson.id)
        compose.onNode(hasText("Diego") and hasText("Sin estado")).assertIsDisplayed()
        compose.onNodeWithText("Elena").assertDoesNotExist()

        row.performScrollToKey(student.id)
        studentStatus.performClick()
        compose.onNodeWithTag("near-heading-Personas").assertIsDisplayed()
        compose.runOnIdle { assertEquals(student, opened) }
    }

    @Test fun manualStatusIsVisibleDuringClassAndCanBeChanged() {
        var capturedText = ""
        var duration = 0L
        show(object : AccountActions {
            override fun setStatus(text: String, minutes: Long) { capturedText = text; duration = minutes }
        })
        compose.onNodeWithText("En camino a casa").assertIsDisplayed()
        screenshot("account-today")
        compose.onNodeWithText("Cambiar mi estado").performScrollTo().performClick()
        compose.onNodeWithText("Tu estado, ahora").assertIsDisplayed()
        compose.onNodeWithText("¿Qué estás haciendo?").performTextReplacement("Descansando")
        compose.onNodeWithText("30 min").performClick()
        compose.onNodeWithText("Compartir estado").performScrollTo().performClick()
        assertEquals("Descansando", capturedText)
        assertEquals(30L, duration)
    }

    @Test fun scheduleEditorBlocksConflictsAndAllowsVirtualClassDuringWork() {
        val otherDay = (now.dayOfWeek.value % 7) + 1
        val thirdDay = (otherDay % 7) + 1
        val work = schedule.copy(id = "work", dayOfWeek = otherDay, title = "Turno", category = "work")
        var savedTitle = ""
        var savedModality = ""
        show(object : AccountActions {
            override fun saveSchedules(draftId: String, activities: List<ScheduleDto>) {
                assertEquals(setOf(otherDay, thirdDay), activities.map { it.dayOfWeek }.toSet())
                assertEquals(2, activities.map { it.id }.distinct().size)
                activities.forEach {
                    savedTitle = it.title
                    savedModality = it.modality
                    assertEquals("university", it.category)
                    assertEquals("21:01", it.startTime)
                    assertEquals("22:01", it.endTime)
                }
            }
        }, snapshot = state.copy(schedules = listOf(schedule, work)))
        compose.onNodeWithTag("near-tab-Horario").performClick()
        compose.onNodeWithTag("near-heading-Horario").assertIsDisplayed()
        screenshot("account-schedule")
        compose.onNodeWithText("Añadir actividad").performScrollTo().performClick()
        val heading = compose.onNodeWithText("Nueva actividad")
        repeat(3) {
            heading.performTouchInput { swipeDown(endY = bottom + 350f) }
            heading.assertIsDisplayed()
        }
        listOf("30 min", "1 h", "90 min").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        compose.onNodeWithText("Título").performTextInput("Nuevo proyecto")
        // Conflicts stay hidden while editing and only appear after trying to save.
        val conflict = compose.onNodeWithText("Coincide con «Proyecto de investigación»", substring = true)
        conflict.assertDoesNotExist()
        compose.onNodeWithText("Guardar actividad").performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        conflict.assertExists()
        assertEquals("", savedTitle)
        compose.onNodeWithText("Tipo").performScrollTo().performClick()
        compose.onNodeWithText("Trabajo").performClick()
        conflict.assertDoesNotExist()
        compose.onNodeWithText("Guardar actividad").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        conflict.assertExists()
        compose.onNodeWithText("Tipo").performScrollTo().performClick()
        compose.onNode(hasText("Universidad") and hasClickAction()).performClick()
        // Use a work activity on a different day to check the allowed pairing.
        val dayLabels = listOf("Lunes", "Martes", "Miércoles", "Jueves", "Viernes", "Sábado", "Domingo")
        compose.onNodeWithContentDescription(dayLabels[otherDay - 1]).performScrollTo().performClick()
        compose.onNodeWithContentDescription(dayLabels[thirdDay - 1]).performScrollTo().performClick()
        compose.onNodeWithText("Modalidad").performScrollTo().performClick()
        compose.onNodeWithText("Virtual").performClick()
        compose.onNodeWithText("Guardar actividad").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("", savedTitle)
        compose.onNodeWithText("Coincide con «Proyecto de investigación» el ${dayLabels[now.dayOfWeek.value - 1]}",
            substring = true, ignoreCase = true).assertExists()
        compose.onNode(hasContentDescription(dayLabels[now.dayOfWeek.value - 1]) and isSelected()).performScrollTo().performClick()
        compose.onNodeWithText("Inicio").performScrollTo().performClick()
        compose.onNodeWithText("Hora de inicio").assertIsDisplayed()
        compose.onNodeWithText("01").performClick()
        compose.onNodeWithText("p. m.").performClick()
        screenshot("account-schedule-wheel")
        compose.onNodeWithText("Aplicar hora").performClick()
        compose.onNodeWithText("9:01 p. m.").assertIsDisplayed()
        compose.onNodeWithText("Fin").performScrollTo().performClick()
        compose.onNodeWithText("Hora de fin").assertIsDisplayed()
        compose.onNodeWithText("p. m.").performClick()
        compose.onNodeWithText("Aplicar hora").performClick()
        screenshot("account-schedule-editor")
        compose.onNodeWithText("Guardar actividad").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("Nuevo proyecto", savedTitle)
        assertEquals("virtual", savedModality)
        compose.onNodeWithText("Cancelar").performScrollTo().performClick()
        heading.assertDoesNotExist()
    }

    @Test fun scheduleEditorIgnoresItsOwnSavedRowAndReusesIdOnRetry() {
        val snapshot = mutableStateOf(state.copy(schedules = emptyList()))
        val attempts = mutableListOf<String>()
        val actions = object : AccountActions {
            override fun saveSchedules(draftId: String, activities: List<ScheduleDto>) {
                val row = activities.single().copy(userId = own.id)
                attempts += row.id
                snapshot.value = if (attempts.size == 1) {
                    snapshot.value.copy(busy = true, schedules = listOf(row))
                } else {
                    snapshot.value.copy(busy = false, error = null, savedScheduleDraftId = draftId,
                        notice = "Actividad guardada.", schedules = listOf(row))
                }
            }
        }
        compose.setContent { NearTheme { AccountContent(snapshot.value, actions) } }
        compose.onNodeWithTag("near-tab-Horario").performClick()
        compose.onNodeWithText("Añadir actividad").performScrollTo().performClick()
        compose.onNodeWithText("Título").performTextReplacement("Clase nueva")
        val save = compose.onNodeWithText("Guardar actividad")
        save.performSemanticsAction(SemanticsActions.OnClick)
        save.assertIsNotEnabled()
        compose.onNodeWithText("Coincide con «Clase nueva»", substring = true).assertDoesNotExist()

        compose.runOnIdle {
            snapshot.value = snapshot.value.copy(busy = false, error = "No se pudo confirmar el guardado.")
        }
        save.assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Nueva actividad").assertDoesNotExist()
        compose.onNodeWithText("Clase nueva").assertExists()
        assertEquals(2, attempts.size)
        assertEquals(attempts.first(), attempts.last())
    }

    @Test fun editorPreservesTheOvernightFlagAndRejectsMissingFlag() {
        val night = schedule.copy(id = "night", startTime = "19:00", endTime = "07:00",
            title = "Turno nocturno", category = "work", endsNextDay = true)
        var saved: ScheduleDto? = null
        show(object : AccountActions {
            override fun saveSchedules(draftId: String, activities: List<ScheduleDto>) {
                saved = activities.single()
            }
        }, snapshot = state.copy(schedules = listOf(night)))
        compose.onNodeWithTag("near-tab-Horario").performClick()
        compose.onNodeWithText("(+1 día)", substring = true).assertExists()
        compose.onNodeWithContentDescription("Opciones de Turno nocturno").performScrollTo().performClick()
        compose.onNodeWithText("Serie semanal").performClick()
        val overnight = compose.onNodeWithText("Termina al día siguiente")
        overnight.assertIsOn().performScrollTo().performClick()
        compose.onNodeWithText("Guardar actividad").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        assertNull(saved)
        compose.onNodeWithText("Activa «Termina al día siguiente»", substring = true).assertExists()
        overnight.performScrollTo().performClick()
        compose.onNodeWithText("Guardar actividad").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("night", saved?.id)
        assertEquals("19:00", saved?.startTime)
        assertEquals("07:00", saved?.endTime)
        assertTrue(saved?.endsNextDay == true)
        screenshot("overnight-editor")
    }

    @Test fun todaysAgendaIncludesTheShiftThatStartedYesterday() {
        val night = schedule.copy(id = "night", dayOfWeek = (now.dayOfWeek.value + 5) % 7 + 1,
            startTime = "19:00", endTime = "07:00", title = "Turno nocturno",
            category = "work", endsNextDay = true)
        show(snapshot = state.copy(schedules = listOf(night), statuses = emptyList()))
        compose.onNodeWithText("Desde ayer").performScrollTo().assertIsDisplayed()
        screenshot("overnight-agenda")
    }

    @Test fun peopleExplainsMessagesAndKeepsConfigurationOutOfMainFlow() {
        var sent = ""
        show(object : AccountActions { override fun send(message: QuickMessage) { sent = message.id } })
        compose.onNodeWithTag("near-tab-Personas").performClick()
        compose.onNodeWithTag("near-heading-Personas").assertIsDisplayed()
        compose.onNodeWithText("Configura un botón").assertDoesNotExist()
        screenshot("account-people")
        compose.onNodeWithText("Enviar mensaje").performScrollTo().performClick()
        compose.onNodeWithText("Mensaje para Ana").assertIsDisplayed()
        compose.onNodeWithText("¿Todo bien?").performScrollTo().performClick()
        assertEquals("quick", sent)
        compose.onNodeWithText("Mis mensajes").performScrollTo().performClick()
        compose.onNodeWithText("Tus mensajes rápidos").assertIsDisplayed()
        compose.onNodeWithText("¿Qué quieres decir?").assertIsDisplayed()
        compose.onNodeWithText("Nombre del botón").assertDoesNotExist()
        screenshot("account-messages")
    }

    @Test fun invitationHasShortReadableCodeAndSeparateJoinFlow() {
        var accepted = ""
        show(object : AccountActions { override fun accept(code: String) { accepted = code } })
        compose.onNodeWithTag("near-tab-Personas").performClick()
        compose.onNodeWithText("Conectar con alguien").performScrollTo().performClick()
        compose.onNodeWithText("ABCD-EFGH").assertIsDisplayed()
        screenshot("account-invitation")
        compose.onNodeWithText("Tengo un código").performClick()
        compose.onNodeWithText("Código de invitación").performTextInput("abcd-efgh")
        compose.onNodeWithText("Conectar y compartir").performClick()
        assertEquals("abcd-efgh", accepted)
    }
    @Test fun unnamedAccountMustCompleteProfileBeforeOpeningSchedules() {
        var saved = ""
        compose.setContent { NearTheme {
            AccountContent(state.copy(profile = own.copy(displayName = "Mi cuenta", username = null)), object : AccountActions {
                override fun saveProfile(name: String, username: String) { saved = name }
            })
        } }
        compose.onNodeWithText("Completa tu perfil").assertIsDisplayed()
        compose.onNodeWithText("Horario").assertDoesNotExist()
        compose.onNodeWithText("Guardar y continuar").assertIsNotEnabled()
        compose.onNodeWithText("Nombre visible").performTextInput("  Ana  ")
        compose.onNodeWithText("Guardar y continuar").assertIsNotEnabled()
        compose.onNodeWithText("Nombre de usuario").performTextInput("ana_123")
        compose.onNodeWithText("Guardar y continuar").performScrollTo().performClick()
        assertEquals("Ana", saved)
        screenshot("account-complete-profile")
    }

    @Test fun ownNameCanBeEditedFromAccount() {
        var saved = ""
        show(object : AccountActions { override fun saveProfile(name: String, username: String) { saved = name } })
        compose.onNodeWithText("Perfil").performClick()
        compose.onNodeWithText("Editar perfil").performScrollTo().performClick()
        compose.onNodeWithText("Guardar perfil").assertIsNotEnabled()
        compose.onNodeWithText("Nombre visible").performTextReplacement("Miguel")
        compose.onNodeWithText("Guardar perfil").performScrollTo().performClick()
        assertEquals("Miguel", saved)
        screenshot("account-edit-profile")
    }

    @Test fun loginUsesOnlyUsernameAndOffersAuthorizedRegistration() {
        compose.setContent { NearTheme { AccountContent(AccountState(initializing = false), object : AccountActions {}) } }
        // The mascot and the arched panel make the form taller than small screens: scroll before checking.
        compose.onNodeWithText("Entrar").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Nombre de usuario").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Correo electrónico").assertDoesNotExist()
        compose.onNodeWithText("Crear cuenta").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("No recibí mi confirmación").assertDoesNotExist()
        compose.onNodeWithContentDescription("Mostrar contraseña").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Ocultar contraseña").assertIsDisplayed()
        compose.onNodeWithContentDescription("Ocultar contraseña").performClick()
        compose.onAllNodesWithContentDescription("Near").assertCountEquals(1)
        screenshot("blue-login", composeOnly = true)
    }

    @Test fun registrationRequiresMatchingPasswordsAndSubmitsUserChoices() {
        var submitted = false
        compose.setContent { NearTheme {
            AccountContent(AccountState(initializing = false), object : AccountActions {
                override fun register(name: String, email: String, username: String, password: String, confirmation: String) {
                    assertEquals("Chosen Name", name)
                    assertEquals("signup@example.test", email)
                    assertEquals("chosen_user", username)
                    assertEquals("local-test-password", password)
                    assertEquals(password, confirmation)
                    submitted = true
                }
            })
        } }
        compose.onNodeWithText("Crear cuenta").performScrollTo().performClick()
        compose.onNodeWithText("No recibí mi confirmación").assertExists()
        compose.onAllNodesWithContentDescription("Near").assertCountEquals(1)
        compose.onNodeWithText("Nombre visible").performScrollTo().performTextInput("Chosen Name")
        compose.onNodeWithText("Correo electrónico").performScrollTo().performTextInput("signup@example.test")
        compose.onNodeWithText("Nombre de usuario").performScrollTo().performTextInput("chosen_user")
        compose.onNodeWithText("Contraseña").performScrollTo().performTextInput("local-test-password")
        compose.onNodeWithText("Confirmar contraseña").performScrollTo().performTextInput("wrong-password")
        compose.onNodeWithText("Registrarme").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Confirmar contraseña").performScrollTo().performTextReplacement("local-test-password")
        compose.onNodeWithText("Registrarme").performScrollTo().performClick()
        assertTrue(submitted)
    }

    @Test fun recoveryLinkRequiresNewPasswordBeforeOpeningAccount() {
        var saved = ""
        var cancelled = false
        show(object : AccountActions {
            override fun setRecoveredPassword(password: String, confirmation: String) { saved = password }
            override fun cancelPasswordRecovery() { cancelled = true }
        }, state.copy(passwordRecovery = true))
        compose.onNodeWithText("Elige una contraseña nueva").assertIsDisplayed()
        // Nothing of the account is reachable around the page.
        compose.onNodeWithText("Hoy").assertDoesNotExist()
        compose.onNodeWithText("Perfil").assertDoesNotExist()
        screenshot("blue-new-password", composeOnly = true)
        compose.onNodeWithText("Nueva contraseña").performScrollTo().performTextInput("local-test-password")
        compose.onNodeWithText("Confirmar contraseña").performScrollTo().performTextInput("other-password")
        compose.onNodeWithText("Guardar contraseña").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Confirmar contraseña").performScrollTo().performTextReplacement("local-test-password")
        compose.onNodeWithText("Guardar contraseña").performScrollTo().performClick()
        assertEquals("local-test-password", saved)
        compose.onNodeWithText("Cancelar y cerrar sesión").performScrollTo().performClick()
        assertTrue(cancelled)
    }

    @Test fun recoveryEmailCountsDownBeforeResending() {
        show(snapshot = AccountState(initializing = false,
            recoveryEmailSent = SentEmail("person@example.test", android.os.SystemClock.elapsedRealtime())))
        compose.onNodeWithText("¿Olvidaste tu contraseña?").performScrollTo().performClick()
        compose.onNodeWithText("Enviamos el enlace a person@example.test", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Reenviar en", substring = true).performScrollTo().assertIsNotEnabled()
    }

    @Test fun confirmationRecoveryBelongsToRegistrationAndCanGoBack() {
        var sentEmail = ""
        compose.setContent { NearTheme {
            AccountContent(AccountState(initializing = false), object : AccountActions {
                override fun resendConfirmation(email: String) { sentEmail = email }
            })
        } }
        compose.onNodeWithText("No recibí mi confirmación").assertDoesNotExist()
        compose.onNodeWithText("Crear cuenta").performScrollTo().performClick()
        compose.onNodeWithText("No recibí mi confirmación").performScrollTo().performClick()
        compose.onNodeWithText("Correo electrónico").performScrollTo().performTextInput("signup@example.test")
        compose.onNodeWithText("Contraseña").assertDoesNotExist()
        screenshot("blue-confirmation-recovery", composeOnly = true)
        compose.onNodeWithText("Enviar confirmación").performScrollTo().performClick()
        assertEquals("signup@example.test", sentEmail)
        compose.onNodeWithText("Volver al registro").performScrollTo().performClick()
        compose.onNodeWithText("Tu gente, más cerca.").performScrollTo().assertIsDisplayed()
    }

    @Test fun todayShowsOnlyTheNextActivityOrTheEndOfTheDay() {
        val local = ZonedDateTime.now(java.time.ZoneId.of("America/Lima"))
        val future = schedule.copy(id = "next", dayOfWeek = local.dayOfWeek.value, startTime = local.plusMinutes(10).toLocalTime().toString(),
            endTime = local.plusMinutes(30).toLocalTime().toString(), title = "Siguiente actividad de prueba")
        // Very late runs cannot have a future start on the same local date.
        org.junit.Assume.assumeTrue(local.plusMinutes(30).toLocalDate() == local.toLocalDate())
        val current = mutableStateOf(state.copy(schedules = listOf(future)))
        compose.setContent { NearTheme { AccountContent(current.value, object : AccountActions {}) } }
        compose.onNodeWithText("Siguiente actividad de prueba").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Ahora").assertExists()
        compose.onNodeWithText("Nada más por hoy").assertDoesNotExist()
        screenshot("blue-today-next", composeOnly = true)
        compose.onNodeWithText("Ver horario").performScrollTo().performClick()
        compose.onNodeWithTag("near-heading-Horario").assertIsDisplayed()
        compose.onNodeWithTag("near-tab-Hoy").performClick()
        current.value = state.copy(schedules = emptyList())
        compose.onNodeWithText("Nada más por hoy").performScrollTo().assertIsDisplayed()
        screenshot("blue-today-finished", composeOnly = true)
    }

    @Test fun confirmationExplainsNextStepAndSupportsResending() {
        var resent = false
        var finished = false
        compose.setContent { NearTheme {
            AccountContent(AccountState(initializing = false, confirmationEmail = "signup@example.test"), object : AccountActions {
                override fun resendConfirmation(email: String) { assertEquals("signup@example.test", email); resent = true }
                override fun finishRegistration() { finished = true }
            })
        } }
        compose.onNodeWithText("Revisa tu correo").assertIsDisplayed()
        compose.onNodeWithText("Contraseña").assertDoesNotExist()
        compose.onNodeWithText("Reenviar confirmación").performScrollTo().performClick()
        assertTrue(resent)
        compose.onNodeWithText("Ya confirmé, iniciar sesión").performScrollTo().performClick()
        assertTrue(finished)
    }

    @Test fun profileRestoresSettingsAndChangesTheme() {
        val current = androidx.compose.runtime.mutableStateOf(state)
        compose.setContent {
            NearTheme(theme = current.value.settings.theme) {
                AccountContent(current.value, object : AccountActions {
                    override fun setAlert(alert: com.example.findme.data.local.AccountAlert, enabled: Boolean) {
                        assertEquals(com.example.findme.data.local.AccountAlert.Messages, alert)
                        current.value = current.value.copy(settings = current.value.settings.copy(messages = enabled))
                    }
                    override fun setTheme(theme: com.example.findme.data.local.AppTheme) {
                        current.value = current.value.copy(settings = current.value.settings.copy(theme = theme))
                    }
                })
            }
        }
        compose.onNodeWithText("Perfil").performClick()
        compose.onNodeWithText("Mensajes recibidos").performScrollTo().assertIsOn().performClick()
        compose.onNodeWithText("Mensajes recibidos").assertIsOff()
        screenshot("account-profile-notifications-compose", composeOnly = true)
        compose.onNodeWithText("Claro").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Claro").assertIsSelected()
        assertEquals(com.example.findme.data.local.AppTheme.Light, current.value.settings.theme)
        screenshot("account-profile-light-compose", composeOnly = true)
        compose.onNodeWithText("Buscar actualizaciones").performScrollTo().assertIsDisplayed()
    }

    @Test fun incomingMessageAppearsWithoutPressingRefresh() {
        val current = androidx.compose.runtime.mutableStateOf(state)
        compose.setContent { NearTheme { AccountContent(current.value, object : AccountActions {}) } }
        compose.onNodeWithTag("near-tab-Personas").performClick()
        compose.onNodeWithText("Te han escrito").assertDoesNotExist()
        compose.runOnIdle {
            current.value = current.value.copy(signals = listOf(ConnectionSignal(
                "local-message", other.id, own.id, "Mensaje de prueba local", java.time.Instant.now().toString()
            )))
        }
        compose.onNodeWithText("Te han escrito").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Mensaje de prueba local").assertIsDisplayed()
        compose.onNodeWithText("Mensajes recientes · Últimas 24 horas").assertIsDisplayed()
    }

}
