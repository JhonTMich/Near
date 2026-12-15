package com.example.findme.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.*
import androidx.glance.action.clickable
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.actionSendBroadcast
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.example.findme.MainActivity
import com.example.findme.R
import com.example.findme.data.local.AccountSettingsRepository
import com.example.findme.domain.model.nextOccurrence
import com.example.findme.domain.model.occurrencesOn
import com.example.findme.reminders.AlarmPreview
import com.example.findme.reminders.ReminderPlan
import com.example.findme.util.NotificationHelper
import kotlinx.coroutines.flow.first
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class DayWidgetReceiver : NearWidgetReceiver()

class DayWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = WidgetStore.data(context)
        val settings = data?.let { AccountSettingsRepository(context).settings(it.owner).first() }
        val zone = runCatching { ZoneId.of(data?.profiles?.find { it.id == data.owner }?.timezone) }
            .getOrDefault(ZoneId.systemDefault())
        val now = ZonedDateTime.now(zone)
        val rows = data?.schedules?.filter { it.userId == data.owner }.orEmpty()
        val current = rows.occurrencesOn(now.toLocalDate(), zone).firstOrNull { now >= it.window.start && now < it.window.end }
        val next = rows.mapNotNull { it.nextOccurrence(now) }.minByOrNull { it.window.start }
        val alarm = settings?.let { ReminderPlan.future(rows, now, it).firstOrNull { item -> item.alarm } }
        fun at(time: ZonedDateTime) = time.format(DateTimeFormatter.ofPattern(
            if (time.toLocalDate() == now.toLocalDate()) "HH:mm" else "dd/MM HH:mm"))
        val headline = when {
            data == null -> "Inicia sesión en Near"
            current != null -> "${current.schedule.title} hasta ${at(current.window.end)}"
            next == null -> "Sin actividades próximas"
            next.leaveAt <= now -> "Hora de salir"
            else -> "Libre hasta ${at(next.leaveAt)}"
        }
        val ink = ColorProvider(Color(0xFF172548))
        val strong = TextStyle(color = ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        val detail = TextStyle(color = ink, fontSize = 13.sp)
        val action = TextStyle(color = ColorProvider(Color(0xFF48318C)), fontWeight = FontWeight.Bold, fontSize = 13.sp)
        provideContent {
            val schedule = actionStartActivity(Intent(context, MainActivity::class.java).setAction(NotificationHelper.OPEN_SCHEDULE))
            Column(GlanceModifier.fillMaxSize().cornerRadius(22.dp).background(ImageProvider(R.drawable.widget_surface_signed_out))
                .padding(12.dp)) {
                Text("Mi día · $headline", style = strong, maxLines = 1)
                Spacer(GlanceModifier.height(5.dp))
                if (next != null) {
                    Text("${at(next.window.start)} · ${next.schedule.title}", style = detail, maxLines = 1)
                    if (next.schedule.travelMinutes > 0) Text("Salir a las ${at(next.leaveAt)}", style = detail, maxLines = 1)
                }
                if (alarm != null) Text("Alarma ${at(alarm.remindAt)} · ${alarm.schedule.title}", style = detail, maxLines = 1)
                Spacer(GlanceModifier.defaultWeight())
                Row(GlanceModifier.fillMaxWidth()) {
                    Text("Ver horario", GlanceModifier.defaultWeight().clickable(schedule).padding(vertical = 8.dp), style = action)
                    if (alarm != null) Text("Omitir alarma", GlanceModifier.clickable(
                        actionSendBroadcast(AlarmPreview.skipIntent(context, alarm))).padding(vertical = 8.dp), style = action)
                }
            }
        }
    }
}
