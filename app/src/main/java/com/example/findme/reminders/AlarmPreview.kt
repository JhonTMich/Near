package com.example.findme.reminders

import android.app.*
import androidx.core.content.edit
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import com.example.findme.R
import com.example.findme.data.local.AccountSettingsRepository
import com.example.findme.reminders.ActivityReminders.Next
import com.example.findme.util.NotificationHelper
import com.example.findme.widget.WidgetStore
import kotlinx.coroutines.flow.first
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal object AlarmPreview {
    const val SKIP = "com.example.near.SKIP_ONCE"
    private const val CHANNEL = "near_upcoming"
    private val clock = DateTimeFormatter.ofPattern("HH:mm")

    fun skipIntent(context: Context, item: Next): Intent = Intent(context, ReminderReceiver::class.java)
        .setAction(SKIP).setData(Uri.fromParts("near", item.deliveryId, null))

    suspend fun skip(context: Context, intent: Intent) {
        val data = WidgetStore.data(context) ?: return
        val repo = AccountSettingsRepository(context)
        val settings = repo.settings(data.owner).first()
        val now = ZonedDateTime.now(data.profiles.find { it.id == data.owner }?.timezone?.let { runCatching { java.time.ZoneId.of(it) }.getOrNull() } ?: java.time.ZoneId.systemDefault())
        val item = ReminderPlan.future(data.schedules.filter { it.userId == data.owner }, now, settings)
            .firstOrNull { it.alarm && it.deliveryId == intent.data?.schemeSpecificPart } ?: return
        repo.updateOptions(data.owner) { it.skip(item, true) }
    }

    private fun pending(context: Context) = PendingIntent.getBroadcast(context, 7111,
        Intent(context, ReminderReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)

    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(pending(context))
        val manager = context.getSystemService(NotificationManager::class.java)
        manager?.activeNotifications?.filter { it.notification.channelId == CHANNEL }?.forEach { manager.cancel(it.id) }
    }

    fun sync(context: Context, future: List<Next>, now: ZonedDateTime, minutes: Int, hide: Boolean) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val operation = pending(context)
        val items = future.filter { minutes > 0 && it.alarm && !it.snoozed }
        val at = items.map { it.remindAt.minusMinutes(minutes.toLong()) }.firstOrNull { it > now }
        if (at == null) alarms.cancel(operation)
        else ActivityReminders.scheduleAlarm(context, alarms, at.toInstant().toEpochMilli(), operation, false)
        val window = items.filter { it.remindAt <= now.plusMinutes(minutes.toLong()) }
        val ledger = context.getSharedPreferences("armed_reminders", Context.MODE_PRIVATE)
        val shown = ledger.getStringSet("shown", emptySet()).orEmpty()
        val active = manager.activeNotifications.filter { it.notification.channelId == CHANNEL }.map { it.id }
        val ids = window.map { it.deliveryId.hashCode() }
        (active - ids.toSet()).forEach { manager.cancel(it) }
        window.forEach { item ->
            val id = item.deliveryId.hashCode()
            if (item.deliveryId in shown && id !in active) return@forEach
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Próximas alarmas", NotificationManager.IMPORTANCE_LOW)
                .apply { setSound(null, null); enableVibration(false) })
            val skip = PendingIntent.getBroadcast(context, 0, skipIntent(context, item), PendingIntent.FLAG_IMMUTABLE)
            val view = NotificationHelper.openDate(context, item.start.toLocalDate())
            val notice = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification).setSilent(true).setOnlyAlertOnce(true)
                .setVisibility(if (hide) NotificationCompat.VISIBILITY_SECRET else NotificationCompat.VISIBILITY_PRIVATE)
                .setContentTitle("Alarma a las ${item.remindAt.format(clock)}")
                .setContentText(listOf(item.schedule.title, item.start.format(clock), item.schedule.location)
                    .filter { it.isNotBlank() }.joinToString(" · "))
                .setContentIntent(view).setAutoCancel(true)
                .setTimeoutAfter((item.remindAt.toInstant().toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(1))
                .addAction(R.drawable.ic_notification, "Omitir una vez", skip)
                .addAction(R.drawable.ic_notification, "Ver actividad", view).build()
            try { manager.notify(id, notice) } catch (_: SecurityException) { }
        }
        ledger.edit { putStringSet("shown", window.map { it.deliveryId }.toSet()) }
    }
}
