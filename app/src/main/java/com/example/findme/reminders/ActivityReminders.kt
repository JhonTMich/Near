package com.example.findme.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.WorkManager
import com.example.findme.data.local.AccountSettings
import com.example.findme.data.local.AccountSettingsRepository
import com.example.findme.data.local.ReminderKind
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
 * "Prácticas empieza en 10 min": one alarm for the next of your own activities. When it fires it shows
 * the reminder (as a notification, or ringing as an alarm if the person chose it) and schedules the
 * following one. Your schedule and the switch are read from the widget
 * cache and the account settings, so it works with Near closed and without network.
 */
object ActivityReminders {
    data class Next(val schedule: ScheduleDto, val start: ZonedDateTime, val remindAt: ZonedDateTime) {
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
        schedule.travelMinutes.takeIf { it > 0 } ?: settings.reminderFor(ReminderKind.of(schedule)).minutes
    }

    fun text(next: Next, minutes: Int): Pair<String, String> {
        val lead = when {
            minutes < 60 -> "$minutes min"
            minutes % 60 == 0 -> "${minutes / 60} h"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }
        val label = next.schedule.title.trim()
        val title = if (next.schedule.travelMinutes > 0) "Hora de salir · $label" else "$label empieza en $lead"
        val body = listOf("A las ${formatScheduleTime(next.schedule.startTime)}", next.schedule.location.trim())
            .filter { it.isNotEmpty() }.joinToString(" · ")
        return title to body
    }

    private const val TEST_OWNER = "near.alarm.testOwner"

    internal fun upcoming(schedules: List<ScheduleDto>, now: ZonedDateTime, settings: AccountSettings): Next? =
        if (settings.reminders) next(schedules, now.zone, now, minutesFor(settings)) else null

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

    private fun intent(context: Context) = PendingIntent.getBroadcast(context, 7101,
        Intent(context, ReminderReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun cancel(context: Context) {
        (context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager)?.cancel(intent(context))
    }

    /** True when Android lets reminders arrive at the exact minute (Android 12+ asks the person). */
    fun exactAllowed(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        (context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager)?.canScheduleExactAlarms() == true

    /** Recomputes the single pending alarm from the current schedule and settings. */
    suspend fun reschedule(context: Context) {
        cancel(context)
        val data = WidgetStore.data(context) ?: return
        val settings = AccountSettingsRepository(context).settings(data.owner).first()
        if (!settings.reminders) { ReminderAlarm.cancel(context); return }
        val zone = data.profiles.find { it.id == data.owner }?.timezone
            ?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
        val own = data.schedules.filter { it.userId == data.owner }
        val next = upcoming(own, ZonedDateTime.now(zone), settings) ?: return
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        scheduleAlarm(context, alarms, next.remindAt.toInstant().toEpochMilli(), intent(context),
            clock = settings.reminderFor(ReminderKind.of(next.schedule)).alarm)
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

    /** Fired by the alarm: shows the reminder that is due now, if it still is, then schedules the next. */
    suspend fun fire(context: Context) {
        val data = WidgetStore.data(context)
        if (data != null) {
            val settings = AccountSettingsRepository(context).settings(data.owner).first()
            val zone = data.profiles.find { it.id == data.owner }?.timezone
                ?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
            // Inexact alarms may run a little late: accept a reminder that became due in the last 15 minutes.
            val due = next(data.schedules.filter { it.userId == data.owner }, zone,
                ZonedDateTime.now(zone).minusMinutes(15), minutesFor(settings))
            if (settings.reminders && due != null && !due.remindAt.toInstant().isAfter(Instant.now().plusSeconds(60))
                && due.start.toInstant().isAfter(Instant.now())) {
                val (title, body) = text(due, due.minutes)
                deliver(context, settings, due.schedule.id, title, body, due.start.toInstant().toEpochMilli(),
                    settings.reminderFor(ReminderKind.of(due.schedule)).alarm)
            }
        }
        reschedule(context)
    }

    internal suspend fun onAlarm(context: Context, intent: Intent) {
        if (intent.action != TEST_OWNER) {
            fire(context)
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
            NotificationHelper.show(context, NotificationHelper.Channel.Reminders, "reminder:$id".hashCode(), title, body)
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
