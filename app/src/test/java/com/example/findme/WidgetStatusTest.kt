package com.example.findme

import com.example.findme.data.model.AccountProfile
import com.example.findme.data.model.ScheduleDto
import com.example.findme.data.model.SchedulePause
import com.example.findme.data.model.StatusOverrideDto
import com.example.findme.domain.model.withPauses
import com.example.findme.widget.PeopleRows
import com.example.findme.widget.WidgetBoundaryAlarm
import com.example.findme.widget.WidgetData
import com.example.findme.widget.WidgetScene
import com.example.findme.widget.WidgetStore
import com.example.findme.widget.sceneForSharedStatus
import com.example.findme.widget.streetStatus
import com.example.findme.widget.widgetStatus
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime

class WidgetStatusTest {
    private val now = ZonedDateTime.parse("2026-11-09T10:00:00-05:00[America/Lima]")
    private val lesson = ScheduleDto("class", "me", 1, "09:00", "11:00", "En clase", "Aula 2")

    @Test fun currentActivityAndNextActivityAreSeparate() {
        val next = lesson.copy(id = "next", startTime = "12:00", endTime = "13:00", title = "Almuerzo")
        val status = widgetStatus("Yo", listOf(next, lesson), emptyList(), now)
        assertEquals("En clase", status.title)
        assertTrue(status.detail.contains("Aula 2"))
        assertTrue(status.next.startsWith("Almuerzo"))
    }

    @Test fun cachedScheduleChangesAtEndWithoutFetchingAgain() {
        assertEquals(WidgetScene.UNIVERSITY, widgetStatus("Yo", listOf(lesson), emptyList(), now).scene)
        assertEquals("Libre", widgetStatus("Yo", listOf(lesson), emptyList(), now.withHour(11)).title)
    }

    @Test fun freshnessUsesTheHomeScreenTimeZoneAndShowsFailedRefreshes() {
        val zone = java.time.ZoneId.of("America/Lima")
        val synced = java.time.Instant.parse("2026-12-05T23:00:00Z")
        assertEquals("Actualizado 18:00", WidgetStore.freshnessLabel(synced.toEpochMilli(), false, synced, zone))
        assertEquals("Actualizado 05/12 18:00",
            WidgetStore.freshnessLabel(synced.toEpochMilli(), false, synced.plusSeconds(86_400), zone))
        assertEquals("Sin actualizar", WidgetStore.freshnessLabel(synced.toEpochMilli(), true, synced, zone))
    }

    @Test fun nextBoundaryUsesEachPersonsZoneAndSkipsAnEndAlreadyReached() {
        val contactLesson = lesson.copy(userId = "contact", startTime = "08:00", endTime = "09:30")
        val data = WidgetData(
            "me", listOf(AccountProfile("me", "Yo", "America/Lima"), AccountProfile("contact", "Ana", "America/Mexico_City")),
            listOf(lesson, contactLesson), emptyList()
        )
        val contactEnd = now.plusMinutes(30).toInstant()
        assertEquals(contactEnd, WidgetBoundaryAlarm.nextBoundary(data, now.toInstant()))
        assertEquals(now.plusHours(1).toInstant(), WidgetBoundaryAlarm.nextBoundary(data, contactEnd))
    }

    @Test fun nextBoundaryUsesAnActiveSharedStatusExpiryBeforeTheNextActivity() {
        val expiry = now.plusMinutes(5).toInstant()
        val manual = StatusOverrideDto("override", "me", true, "En casa", expiresAt = expiry.toString())
        val inactive = manual.copy(id = "inactive", isActive = false, expiresAt = now.plusMinutes(1).toInstant().toString())
        val next = lesson.copy(startTime = "12:00", endTime = "13:00")
        val data = WidgetData("me", listOf(AccountProfile("me", "Yo", "America/Lima")), listOf(next), listOf(manual, inactive))
        assertEquals(expiry, WidgetBoundaryAlarm.nextBoundary(data, now.toInstant()))
        assertEquals(now.plusHours(2).toInstant(), WidgetBoundaryAlarm.nextBoundary(data, expiry))
    }

    @Test fun bothWidgetsRespectSavedPausesWithoutOpeningNear() {
        val later = lesson.copy(id = "later", dayOfWeek = 2)
        val contactLesson = lesson.copy(id = "contact-class", userId = "contact")
        val profiles = listOf(AccountProfile("me", "Yo", "America/Lima"), AccountProfile("contact", "Ana", "America/Lima"))
        val date = now.toLocalDate().toString()
        val pauses = profiles.map { SchedulePause(userId = it.id, title = "Feriado", startDate = date, endDate = date) }
        val schedules = listOf(lesson, later, contactLesson).withPauses(pauses)
        val cache = Json.encodeToString(WidgetData.serializer(), WidgetData("me", profiles, schedules, emptyList()))
        val data = checkNotNull(WidgetStore.decode(cache))

        val own = widgetStatus("Yo", data.schedules.filter { it.userId == data.owner }, data.statuses, now)
        assertTrue(own.free)
        assertTrue(own.next.contains("mañana"))
        val contact = PeopleRows.build(data.owner, data.profiles, data.schedules, data.statuses, now.toInstant()).single()
        assertEquals("Libre", contact.title)
        assertFalse(contact.busy)
        assertEquals(now.plusDays(1).withHour(9).toInstant(), WidgetBoundaryAlarm.nextBoundary(data, now.toInstant()))
    }

    @Test fun manualStatusWinsUntilItsExactExpiry() {
        val manual = StatusOverrideDto("override", "me", true, "En casa", expiresAt = now.plusMinutes(5).toInstant().toString())
        assertEquals("En casa", widgetStatus("Yo", listOf(lesson), listOf(manual), now).title)
        assertEquals("En clase", widgetStatus("Yo", listOf(lesson), listOf(manual), now.plusMinutes(5)).title)
    }

    @Test fun overnightShiftShowsTomorrowOnlyBeforeMidnight() {
        val shift = lesson.copy(dayOfWeek = 7, startTime = "19:00", endTime = "07:00", title = "Turno", category = "work", endsNextDay = true)
        val before = now.minusDays(1).withHour(23)
        assertTrue(widgetStatus("Yo", listOf(shift), emptyList(), before).detail.contains("mañana"))
        val after = now.withHour(1)
        assertEquals("Turno", widgetStatus("Yo", listOf(shift), emptyList(), after).title)
        assertFalse(widgetStatus("Yo", listOf(shift), emptyList(), after).detail.contains("mañana"))
        assertEquals("Libre", widgetStatus("Yo", listOf(shift), emptyList(), now.withHour(7)).title)
    }

    @Test fun upcomingActivityWrapsTheWeek() {
        val sunday = now.minusDays(1).withHour(23)
        assertTrue(widgetStatus("Yo", listOf(lesson), emptyList(), sunday).next.contains("mañana"))
    }

    @Test fun emptyScheduleShowsFreeWithoutInventingAnActivity() {
        val state = widgetStatus("Yo", emptyList(), emptyList(), now)
        assertEquals("Libre", state.title)
        assertEquals("Libre · de relajo", state.next)
    }

    @Test fun eachStateUsesTheSceneOfItsCategory() {
        val work = lesson.copy(title = "Oficina", category = "work")
        val lunch = lesson.copy(title = "Almuerzo", category = "free")
        assertEquals(WidgetScene.WORK, widgetStatus("Yo", listOf(work), emptyList(), now).scene)
        assertEquals("Trabajando", widgetStatus("Yo", listOf(work), emptyList(), now).label)
        assertEquals(WidgetScene.FREE, widgetStatus("Yo", listOf(lunch), emptyList(), now).scene)
        assertEquals("En clase", widgetStatus("Yo", listOf(lesson), emptyList(), now).label)
        assertEquals(WidgetScene.FREE, widgetStatus("Yo", emptyList(), emptyList(), now).scene)
    }

    @Test fun sharedStatusSceneFollowsItsWords() {
        assertEquals(WidgetScene.WORK, sceneForSharedStatus("Reunión en la oficina"))
        assertEquals(WidgetScene.UNIVERSITY, sceneForSharedStatus("En la biblioteca"))
        assertEquals(WidgetScene.FREE, sceneForSharedStatus("En casa"))
        val manual = StatusOverrideDto("override", "me", true, "En casa", expiresAt = now.plusMinutes(5).toInstant().toString())
        val state = widgetStatus("Yo", listOf(lesson), listOf(manual), now)
        assertTrue(state.shared)
        assertEquals(WidgetScene.FREE, state.scene)
    }

    @Test fun streetStatusIsAnOccasionalSceneOfItsOwn() {
        val onTheWay = streetStatus("IoT", "IoT · 7:00 a. m.")
        assertEquals(WidgetScene.STREET, onTheWay.scene)
        assertEquals("En calle", onTheWay.label)
        assertEquals("En camino", onTheWay.title)
        assertEquals("Hacia IoT", onTheWay.detail)
        assertEquals("Saliendo", streetStatus(" ", "IoT · 7:00 a. m.").detail)
        // Schedules never produce it: it is only turned on by hand.
        assertTrue(listOf(lesson).none { widgetStatus("Yo", listOf(it), emptyList(), now).scene == WidgetScene.STREET })
    }
}
