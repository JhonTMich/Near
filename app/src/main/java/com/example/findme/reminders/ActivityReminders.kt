package com.example.findme.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import androidx.core.content.edit
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.WorkManager
import com.example.findme.data.local.AccountSettings
import com.example.findme.data.local.AccountSettingsRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.example.findme.data.model.ScheduleDto
import com.example.findme.domain.model.formatScheduleTime
import com.example.findme.domain.model.nextOccurrence
import com.example.findme.places.AutoPlaces
import com.example.findme.util.NotificationHelper
import com.example.findme.widget.GlanceWidgetWorker
import com.example.findme.widget.NearWidgets
import com.example.findme.widget.WidgetStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Independently arms the next ring, notification and preview. Each wake-up checks all pending
 * occurrences against the current local schedule, even when the device is offline.
 */
object ActivityReminders {
    data class Next(val schedule: ScheduleDto, val start: ZonedDateTime, val remindAt: ZonedDateTime,
                    val alarm: Boolean = false, val departure: Boolean = false,
                    val lead: Int = 0, val snoozed: Boolean = false) {
        val key get() = "${schedule.userId}:${schedule.id}:${start.toInstant().toEpochMilli()}:$lead:$alarm:$departure"
        val deliveryId get() = "$key:${remindAt.toInstant().toEpochMilli()}"
        val minutes: Int get() = java.time.Duration.between(remindAt, start).toMinutes().toInt()
    }

    /** The earliest reminder still ahead of [now]: each activity [minutes] before its next weekly start. */
    fun next(schedules: List<ScheduleDto>, zone: ZoneId, now: ZonedDateTime, minutes: Int): Next? =
        next(schedules, zone, now) { minutes }

    /**
     * The earliest reminder still ahead of [now], each activity [minutesFor] it before its next start.
     * An activity whose kind has no reminder (0 minutes) is skipped.
     */
    fun next(schedules: List<ScheduleDto>, zone: ZoneId, now: ZonedDateTime, minutesFor: (ScheduleDto) -> Int): Next? {
        val local = now.withZoneSameInstant(zone)
        return schedules.mapNotNull { schedule ->
            val minutes = minutesFor(schedule).takeIf { it > 0 } ?: return@mapNotNull null
            schedule.nextOccurrence(local.plusMinutes(minutes.toLong()))?.let { occurrence ->
                val start = occurrence.window.start
                Next(occurrence.schedule, start, start.minusMinutes(minutes.toLong()))
            }
        }.minByOrNull { it.remindAt.toInstant() }
    }

    /** Each activity's lead time from the reminder chosen for its kind. */
    fun minutesFor(settings: AccountSettings): (ScheduleDto) -> Int = { schedule ->
        settings.rules(schedule).maxOfOrNull { it.minutes } ?: 0
    }

    fun text(next: Next, minutes: Int): Pair<String, String> {
        val lead = when {
            minutes < 60 -> "$minutes min"
            minutes % 60 == 0 -> "${minutes / 60} h"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }
        val label = next.schedule.title.trim()
        val title = when {
            next.departure -> "Hora de salir · $label"
            minutes <= 0 -> "$label empieza ahora"
            else -> "$label empieza en $lead"
        }
        val body = listOf("A las ${formatScheduleTime(next.schedule.startTime)}", next.schedule.location.trim())
            .filter { it.isNotEmpty() }.joinToString(" · ")
        return title to body
    }

    private const val TEST_OWNER = "near.alarm.testOwner"

    internal fun upcoming(schedules: List<ScheduleDto>, now: ZonedDateTime, settings: AccountSettings): Next? =
        ReminderPlan.future(schedules, now, settings).firstOrNull()

    private fun testIntent(context: Context, owner: String? = null) = PendingIntent.getBroadcast(context, 7104,
        Intent(context, ReminderReceiver::class.java).setAction(TEST_OWNER).putExtra(TEST_OWNER, owner),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    internal fun scheduleTest(context: Context, owner: String): Boolean {
        val alarms = checkNotNull(context.getSystemService(AlarmManager::class.java))
        return scheduleAlarm(context, alarms, Instant.now().plusSeconds(60).toEpochMilli(),
            testIntent(context, owner), clock = true)
    }

    internal fun cancelTest(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(testIntent(context))
    }

    private fun intent(context: Context, clock: Boolean) = PendingIntent.getBroadcast(context, if (clock) 7110 else 7101,
        Intent(context, ReminderReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun cancel(context: Context) {
        AlarmPreview.cancel(context)
        val alarms = context.getSystemService(AlarmManager::class.java)
        for (clock in listOf(true, false)) alarms?.cancel(intent(context, clock))
        ledger(context).edit { clear() }
    }

    /** True when Android lets reminders arrive at the exact minute (Android 12+ asks the person). */
    fun exactAllowed(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        (context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager)?.canScheduleExactAlarms() == true

    private val mutex = Mutex()
    private fun ledger(context: Context) = context.getSharedPreferences("armed_reminders", Context.MODE_PRIVATE)

    /** Keep the next audible alarm independent from silent reminders. Reconcile late callbacks
     * only against previously armed occurrences, never against a new rule just saved by the user. */
    suspend fun reschedule(context: Context) = mutex.withLock {
        val data = WidgetStore.data(context) ?: return@withLock cancel(context)
        val repository = AccountSettingsRepository(context)
        val settings = repository.settings(data.owner).first()
        if (!settings.reminders) {
            cancel(context)
            ReminderAlarm.cancel(context)
            return@withLock
        }
        val zone = data.profiles.find { it.id == data.owner }?.timezone
            ?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
        val now = ZonedDateTime.now(zone)
        val own = data.schedules.filter { it.userId == data.owner }
        val items = ReminderPlan.items(own, now, settings)
        val options = settings.options
        val available = items.filterNot { it.key in options.skipped }
        val store = ledger(context)
        val due = ReminderPlan.due(available, store.getStringSet("pending", emptySet()).orEmpty(), now)
        val future = available.filter { it.remindAt > now }
        val alarms = checkNotNull(context.getSystemService(AlarmManager::class.java))
        for (clock in listOf(true, false)) {
            val at = future.firstOrNull { it.alarm == clock }?.remindAt
            val operation = intent(context, clock)
            if (at == null) alarms.cancel(operation)
            else scheduleAlarm(context, alarms, at.toInstant().toEpochMilli(), operation, clock)
        }
        store.edit { putStringSet("pending", future.map { it.deliveryId }.toSet()) }
        AlarmPreview.sync(context, future, now, options.preview, options.privateAlarms)
        val valid = items.mapTo(mutableSetOf()) { it.key }
        if (options.snoozes.keys.any { it !in valid } || options.skipped.values.any { it < now.toInstant().toEpochMilli() }) {
            repository.updateOptions(data.owner) { current ->
                current.copy(skipped = current.skipped.filterValues { it >= now.toInstant().toEpochMilli() },
                    snoozes = current.snoozes.filter { (id, at) -> id in valid || options.snoozes[id] != at })
            }
        }
        ReminderAlarm.ringing.value?.let { active ->
            if (active.startsAt > 0 && active.id !in valid) ReminderAlarm.stop(context)
        }
        for (item in due) {
            if (item.departure && options.skipAtDestination && AutoPlaces.hasBackground(context)) {
                val inside = AutoPlaces.inside(context, data.owner)
                if (AutoPlaces.placesFor(item.schedule, AutoPlaces.places(context, data.owner)).any { it.id in inside }) continue
            }
            val remaining = (java.time.Duration.between(now, item.start).seconds + 59) / 60
            val (title, body) = text(item, remaining.toInt())
            deliver(context, settings, item.key, title, body, item.start.toInstant().toEpochMilli(), item.alarm)
        }
    }

    /**
     * Exact when Android allows it, otherwise as close as Doze permits. A [clock] alarm is a user-visible
     * alarm clock: Android shows it in the status bar and never delays it.
     */
    internal fun scheduleAlarm(context: Context, alarms: AlarmManager, at: Long, operation: PendingIntent, clock: Boolean): Boolean {
        if (exactAllowed(context)) {
            try {
                if (clock) alarms.setAlarmClock(AlarmManager.AlarmClockInfo(at,
                    NotificationHelper.openSchedule(context)), operation)
                else alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
                return true
            } catch (_: SecurityException) {
                // Android may revoke exact alarm access between the check and scheduling.
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
        return false
    }

    internal suspend fun onAlarm(context: Context, intent: Intent) {
        if (intent.action != TEST_OWNER) {
            if (intent.action == AlarmPreview.SKIP) AlarmPreview.skip(context, intent)
            reschedule(context)
            NearWidgets.updateAll(context)
            return
        }
        val owner = intent.getStringExtra(TEST_OWNER) ?: return
        val settings = AccountSettingsRepository(context).settings(owner).first()
        deliver(context, settings, "test", "Prueba de la alarma de Near",
            "La alarma programada se recibió.", startsAt = 0L, alarm = true)
    }

    private fun deliver(context: Context, settings: AccountSettings, id: String, title: String,
                        body: String, startsAt: Long, alarm: Boolean) {
        val ringing = ReminderAlarm.Ringing.of(id, title, body, startsAt, settings)
        if (!alarm || !ReminderAlarm.ring(context, ringing)) {
            NotificationHelper.show(context, NotificationHelper.Channel.Reminders, "reminder:$id".hashCode(), title, body,
                owner = id.substringBefore(':', "").ifBlank { null }, hide = settings.options.privateAlarms)
        } else if (startsAt > 0) {
            com.example.findme.util.NoticeHistory.record(context, id.substringBefore(':'), "reminder:$id".hashCode(), title, body)
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { ActivityReminders.onAlarm(context.applicationContext, intent) } finally { pending.finish() }
        }
    }
}

/** Reminder and widget alarms are lost on reboot and must follow time or time-zone changes. */
class RemindersRescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                coroutineScope {
                    val app = context.applicationContext
                    val replacing = intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
                    if (replacing || intent.action == Intent.ACTION_BOOT_COMPLETED) {
                        if (NearWidgets.anyPlaced(app)) {
                            runCatching {
                                GlanceWidgetWorker.ensurePeriodicUpdate(app)
                                GlanceWidgetWorker.enqueueRefresh(app)
                            }.onFailure { android.util.Log.w("ActivityReminders", "Could not restart widget sync", it) }
                        }
                        launch {
                            withTimeoutOrNull(8_000) {
                                runCatching { AutoPlaces.restore(app) }
                                    .onFailure { android.util.Log.w("AutoPlaces", "Could not restore geofences", it) }
                            }
                        }
                    }
                    if (intent.action == Intent.ACTION_TIMEZONE_CHANGED) {
                        // The schedule is read in the profile's zone: sync now so the profile follows the
                        // phone and everything below is rescheduled again with the new zone.
                        runCatching { GlanceWidgetWorker.enqueueRefresh(app, latest = true) }
                            .onFailure { android.util.Log.w("ActivityReminders", "Could not sync after a time zone change", it) }
                    }
                    if (replacing) {
                        runCatching { WorkManager.getInstance(app).cancelUniqueWork("WidgetStatusBoundary") }
                            .onFailure { android.util.Log.w("ActivityReminders", "Could not cancel legacy widget work", it) }
                    }
                    runCatching { NearWidgets.refreshClock(app) }
                        .onFailure { android.util.Log.w("ActivityReminders", "Could not refresh widgets", it) }
                    runCatching { ActivityReminders.reschedule(app) }
                        .onFailure { android.util.Log.w("ActivityReminders", "Could not reschedule reminders", it) }
                }
            } finally { pending.finish() }
        }
    }
}
