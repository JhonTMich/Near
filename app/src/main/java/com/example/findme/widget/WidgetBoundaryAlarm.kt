package com.example.findme.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.findme.data.repository.StatusRepository
import com.example.findme.domain.model.nextOccurrence
import com.example.findme.domain.model.occurrencesOn
import com.example.findme.reminders.ActivityReminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId

/** One silent alarm for the next change shown by either widget. */
internal object WidgetBoundaryAlarm {
    private val rescheduleMutex = Mutex()

    suspend fun reschedule(context: Context) = rescheduleMutex.withLock {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return@withLock
        val next = WidgetStore.data(context)?.let { nextBoundary(it, Instant.now()) }
        val operation = pendingIntent(context)
        if (next == null || !NearWidgets.anyPlaced(context)) {
            alarms.cancel(operation)
        } else {
            // Round up so an expiry with fractional milliseconds is never rendered early.
            val at = next.toEpochMilli() + if (next.nano % 1_000_000 == 0) 0L else 1L
            ActivityReminders.scheduleAlarm(context, alarms, at, operation, clock = false)
        }
    }

    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(context))
    }

    private fun pendingIntent(context: Context) = PendingIntent.getBroadcast(
        context, 7103, Intent(context, WidgetBoundaryReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE
    )

    internal fun nextBoundary(data: WidgetData, instant: Instant): Instant? {
        val schedulesByPerson = data.schedules.groupBy { it.userId }
        val scheduleBoundaries = data.profiles.flatMap { person ->
            val zone = runCatching { ZoneId.of(person.timezone) }.getOrDefault(ZoneId.systemDefault())
            val now = instant.atZone(zone)
            val schedules = schedulesByPerson[person.id].orEmpty()
            val starts = schedules.mapNotNull { it.nextOccurrence(now)?.window?.start?.toInstant() }
            val ends = schedules.occurrencesOn(now.toLocalDate(), zone)
                .filter { !it.window.start.isAfter(now) && it.window.end.isAfter(now) }
                .map { it.window.end.toInstant() }
            val departures = schedules.filter { it.travelMinutes > 0 }.mapNotNull {
                it.nextOccurrence(now)?.leaveAt?.toInstant()
            }
            starts + ends + departures
        }
        val expiries = data.statuses.filter { it.isActive }
            .mapNotNull { StatusRepository.parseIsoToInstant(it.expiresAt) }
        return (scheduleBoundaries + expiries).filter { it.isAfter(instant) }.minOrNull()
    }
}

class WidgetBoundaryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(8_000) { NearWidgets.refreshClock(context.applicationContext) }
            } finally {
                pending.finish()
            }
        }
    }
}
