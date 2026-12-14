package com.example.findme

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.edit
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.AppWidgetId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.findme.data.local.dataStore
import com.example.findme.data.model.AccountProfile
import com.example.findme.data.model.ScheduleDto
import com.example.findme.data.model.StatusOverrideDto
import com.example.findme.widget.ConnectionWidget
import com.example.findme.widget.PeopleWidget
import com.example.findme.widget.PeopleWidgetReceiver
import com.example.findme.widget.WidgetStore
import java.io.File
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises real RemoteViews and independent selections without contacting the backend. */
@SuppressLint("RestrictedApi")
@OptIn(ExperimentalGlanceApi::class)
@RunWith(AndroidJUnit4::class)
class StatusWidgetRenderingTest {
    @Test fun dayWidgetAndPreviewSkipOnlyThisOccurrence() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation
            .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        val repo = com.example.findme.data.local.AccountSettingsRepository(context)
        val owner = java.util.UUID.randomUUID().toString()
        val original = context.dataStore.data.first()
        val zone = java.time.ZoneId.of("America/Lima")
        val start = java.time.ZonedDateTime.now(zone).plusMinutes(20).withSecond(0).withNano(0)
        val end = start.plusMinutes(30)
        val row = ScheduleDto("math", owner, start.dayOfWeek.value, start.toLocalTime().toString(),
            end.toLocalTime().toString(), "Matemática", "", endsNextDay = end.toLocalDate() != start.toLocalDate(), travelMinutes = 5)
        val manager = requireNotNull(context.getSystemService(android.app.NotificationManager::class.java))
        try {
            repo.setKindReminder(owner, com.example.findme.data.local.ReminderKind.UNIVERSITY_ONSITE,
                com.example.findme.data.local.KindReminder(10, true))
            WidgetStore.publish(context, owner, listOf(AccountProfile(owner, "Yo")), listOf(row), emptyList())
            val views = com.example.findme.widget.DayWidget().compose(context, id = AppWidgetId(-100005), size = DpSize(300.dp, 180.dp))
            instrumentation.runOnMainSync {
                val text = allText(views.apply(context, FrameLayout(context)))
                assertTrue(text, "Matemática" in text && "Omitir alarma" in text && "Salir a las" in text)
            }
            val preview = kotlinx.coroutines.withTimeout(5_000) {
                while (manager.activeNotifications.none { it.notification.channelId == "near_upcoming" }) kotlinx.coroutines.delay(100)
                manager.activeNotifications.first { it.notification.channelId == "near_upcoming" }.notification
            }
            assertEquals(null, preview.deleteIntent)
            preview.actions.first { it.title == "Omitir una vez" }.actionIntent.send()
            val settings = kotlinx.coroutines.withTimeout(5_000) { repo.settings(owner).first { it.options.skipped.isNotEmpty() } }
            val plan = com.example.findme.reminders.ReminderPlan.future(listOf(row), java.time.ZonedDateTime.now(zone), settings)
            assertEquals(start.plusWeeks(1), plan.first { it.alarm }.start)
            assertTrue(plan.first().departure)
        } finally {
            context.dataStore.edit { prefs ->
                for (key in listOf(WidgetStore.cacheKey, WidgetStore.errorKey)) {
                    original[key]?.let { prefs[key] = it } ?: prefs.remove(key)
                }
            }
            com.example.findme.reminders.ActivityReminders.reschedule(context)
        }
    }

    @Test fun renders4x2AndIndependentPeople() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val ownId = AppWidgetId(-100001)
        val otherId = AppWidgetId(-100002)
        val manager = GlanceAppWidgetManager(context)
        val ownKey = WidgetStore.selectionKey(manager.getAppWidgetId(ownId))
        val otherKey = WidgetStore.selectionKey(manager.getAppWidgetId(otherId))
        val keys = listOf(WidgetStore.cacheKey, WidgetStore.errorKey, ownKey, otherKey)
        val original = context.dataStore.data.first()
        try {
            WidgetStore.publish(context, "widget-test-owner",
                listOf(AccountProfile("widget-test-owner", "Yo"), AccountProfile("widget-test-person", "Ana")),
                emptyList(), listOf(StatusOverrideDto("test", "widget-test-person", true, "En clase",
                    expiresAt = Instant.now().plusSeconds(3600).toString())))
            WidgetStore.select(context, manager.getAppWidgetId(ownId), "widget-test-owner", "widget-test-owner")
            WidgetStore.select(context, manager.getAppWidgetId(otherId), "widget-test-owner", "widget-test-person")
            for ((id, size, expected, filename) in listOf(
                RenderCase(ownId, DpSize(276.dp, 112.dp), "Libre", "widget-4x2-landscape.png"),
                RenderCase(otherId, DpSize(276.dp, 200.dp), "En clase", "widget-4x2.png")
            )) {
                val remoteViews = ConnectionWidget().compose(context, id = id, size = size)
                instrumentation.runOnMainSync {
                    val density = context.resources.displayMetrics.density
                    val width = (size.width.value * density).toInt()
                    val height = (size.height.value * density).toInt()
                    val host = FrameLayout(context)
                    val view = remoteViews.apply(context, host)
                    host.addView(view)
                    host.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    host.layout(0, 0, width, height)
                    val text = allText(host)
                    assertTrue("Expected $expected in rendered widget", text.contains(expected))
                    assertTrue("Each widget must retain its person", text.contains(if (expected == "Libre") "Mi estado" else "Ana"))
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    host.draw(Canvas(bitmap))
                    File(context.getExternalFilesDir(null), filename).outputStream().use {
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                    bitmap.recycle()
                }
            }
        } finally {
            context.dataStore.edit { prefs -> keys.forEach { key ->
                original[key]?.let { prefs[key] = it } ?: prefs.remove(key)
            } }
        }
    }

    @Test fun bothWidgetsRedrawAtOrdinaryScheduleBoundariesWithTheSameData() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val ownId = AppWidgetId(-100003)
        val peopleId = AppWidgetId(-100004)
        val ownKey = WidgetStore.selectionKey(GlanceAppWidgetManager(context).getAppWidgetId(ownId))
        val keys = listOf(WidgetStore.cacheKey, WidgetStore.errorKey, ownKey)
        val original = context.dataStore.data.first()
        val size = DpSize(276.dp, 180.dp)
        val start = Instant.parse("2026-12-14T14:00:00Z")
        try {
            WidgetStore.publish(context, "widget-test-owner", listOf(
                AccountProfile("widget-test-owner", "Yo", "America/Lima"),
                AccountProfile("widget-test-person", "Ana", "UTC"),
            ), listOf(
                ScheduleDto("own", "widget-test-owner", 1, "09:00", "10:00", "Prácticas", "", "work"),
                ScheduleDto("contact", "widget-test-person", 1, "14:00", "15:00", "Ensayo", "", "work"),
            ), emptyList())
            WidgetStore.select(context, GlanceAppWidgetManager(context).getAppWidgetId(ownId), "widget-test-owner", "widget-test-owner")

            for ((instant, busy) in listOf(start.minusSeconds(1) to false, start to true, start.plusSeconds(3600) to false)) {
                val own = ConnectionWidget { instant }.compose(context, id = ownId, size = size)
                val people = PeopleWidget { instant }.compose(context, id = peopleId, size = size)
                instrumentation.runOnMainSync {
                    val ownText = allText(own.apply(context, FrameLayout(context)))
                    val peopleText = allText(people.apply(context, FrameLayout(context)))
                    assertTrue("Own status at $instant: $ownText", ownText.contains(if (busy) "Trabajando" else "Tiempo libre"))
                    assertTrue("Contact status at $instant: $peopleText", peopleText.contains(if (busy) "Ensayo" else "Libre"))
                }
            }
        } finally {
            context.dataStore.edit { prefs -> keys.forEach { key ->
                original[key]?.let { prefs[key] = it } ?: prefs.remove(key)
            } }
        }
    }

    @Test fun compactPeopleWidgetFitsTwoSeparatedCardsAndAnOverflowCount() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val context = target.createConfigurationContext(Configuration(target.resources.configuration).apply { fontScale = 1f })
        val keys = listOf(WidgetStore.cacheKey, WidgetStore.errorKey)
        val original = context.dataStore.data.first()
        val now = Instant.parse("2026-12-14T14:00:00Z")
        val first = "Ana María Fernández Valdez"
        val activity = "Clases de laboratorio de materiales"
        val info = AppWidgetManager.getInstance(context).installedProviders.single {
            it.provider.className == PeopleWidgetReceiver::class.java.name
        }
        assertEquals(AppWidgetProviderInfo.RESIZE_NONE, info.resizeMode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            assertEquals(2, info.targetCellWidth)
            assertEquals(2, info.targetCellHeight)
        }
        try {
            WidgetStore.publish(context, "widget-test-owner", listOf(
                AccountProfile("widget-test-owner", "Yo", "UTC"),
                AccountProfile("ana", first, "UTC"),
                AccountProfile("beto", "Beto", "UTC"),
                AccountProfile("carla", "Carla", "UTC"),
            ), listOf(ScheduleDto("class", "ana", 1, "14:00", "15:00", activity, "")), emptyList())

            val views = PeopleWidget { now }.compose(context, id = AppWidgetId(-100005), size = DpSize(110.dp, 110.dp))
            instrumentation.runOnMainSync {
                val side = (110 * context.resources.displayMetrics.density).toInt()
                val host = FrameLayout(context)
                val preview = RemoteViews(context.packageName, R.layout.widget_people_preview).apply(context, host)
                assertTrue(allText(preview).contains("Tu gente"))
                host.addView(views.apply(context, host))
                val spec = View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY)
                host.measure(spec, spec)
                host.layout(0, 0, side, side)
                val labels = textViews(host).associateBy { it.text.toString() }
                assertTrue("Only two contacts fit", "Carla" !in labels)
                val bounds = listOf("Tu gente", first, activity, "Beto", "Libre", "+1").map { label ->
                    val view = checkNotNull(labels[label]) { "Missing $label" }
                    Rect(0, 0, view.width, view.height).also { rect ->
                        host.offsetDescendantRectToMyCoords(view, rect)
                        assertTrue("$label has visible bounds: $rect", rect.top >= 0 && rect.bottom <= side && !rect.isEmpty)
                    }
                }
                assertTrue("Text stays in its own row: $bounds", bounds.zipWithNext().all { (a, b) -> a.bottom <= b.top })
            }
        } finally {
            context.dataStore.edit { prefs -> keys.forEach { key ->
                original[key]?.let { prefs[key] = it } ?: prefs.remove(key)
            } }
        }
    }

    private data class RenderCase(val id: androidx.glance.GlanceId, val size: DpSize, val expected: String, val filename: String)
    private fun allText(view: View): String = textViews(view).joinToString(" ") { it.text }
    private fun textViews(view: View): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { textViews(view.getChildAt(it)) }
        else -> emptyList()
    }
}
