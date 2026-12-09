package com.example.findme.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.*
import androidx.glance.action.clickable
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.example.findme.MainActivity
import com.example.findme.R
import com.example.findme.data.local.dataStore
import com.example.findme.util.NotificationHelper
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId

class PeopleWidgetReceiver : NearWidgetReceiver()

/** "Near · Tu gente": what each connected person is doing now, busy people first. */
class PeopleWidget(private val now: () -> Instant = Instant::now) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initial = context.dataStore.data.first()
        provideContent {
            val prefs by context.dataStore.data.collectAsState(initial = initial)
            val data = WidgetStore.decode(prefs[WidgetStore.cacheKey])
            val now = now()
            val rows = data?.let { PeopleRows.build(it.owner, it.profiles, it.schedules, it.statuses, now) }.orEmpty()
            val layout = PeopleWidgetLayout(context.resources.configuration.fontScale)
            val shown = rows.take(layout.capacity(LocalSize.current.height.value))
            val openPeople = actionStartActivity(Intent(context, MainActivity::class.java).setAction(NotificationHelper.OPEN_PEOPLE))
            Column(GlanceModifier.fillMaxSize().cornerRadius(24.dp)
                .background(ImageProvider(R.drawable.widget_surface_signed_out))
                .padding(horizontal = 8.dp, vertical = 5.dp).clickable(openPeople)) {
                Row(GlanceModifier.fillMaxWidth().height(layout.headerHeight.dp),
                    verticalAlignment = Alignment.Vertical.CenterVertically) {
                    Text("Tu gente", GlanceModifier.defaultWeight(),
                        style = TextStyle(color = ink, fontSize = 14.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                    if (data != null) {
                        Image(ImageProvider(R.drawable.widget_ic_refresh), "Actualizar",
                            GlanceModifier.size(26.dp).padding(4.dp).clickable(actionRunCallback<RefreshConnectionWidget>()),
                            colorFilter = ColorFilter.tint(ink))
                    }
                }
                Spacer(GlanceModifier.height(2.dp))
                if (shown.isEmpty()) {
                    Text(if (data == null) "Inicia sesión en Near" else "Vincula a alguien en Near",
                        style = TextStyle(color = secondary, fontSize = 11.sp), maxLines = 3)
                }
                shown.forEachIndexed { index, row ->
                    if (index > 0) Spacer(GlanceModifier.height(3.dp))
                    PersonCard(row, layout.rowHeight)
                }
                if (data != null) {
                    Spacer(GlanceModifier.defaultWeight())
                    val time = WidgetStore.syncTime(data.remoteSyncedAt, prefs[WidgetStore.errorKey] != null,
                        now, ZoneId.systemDefault())
                    val remaining = rows.size - shown.size
                    Row(GlanceModifier.fillMaxWidth().height(layout.footerHeight.dp),
                        verticalAlignment = Alignment.Vertical.CenterVertically) {
                        Text(time ?: "Sin actualizar", GlanceModifier.defaultWeight(),
                            style = TextStyle(color = secondary, fontSize = 9.sp), maxLines = 1)
                        if (remaining > 0) Text("+$remaining", GlanceModifier.padding(start = 4.dp),
                            style = TextStyle(color = ink, fontSize = 10.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                    }
                }
            }
        }
    }

    @Composable
    private fun PersonCard(row: PersonRow, height: Float) {
        Row(GlanceModifier.fillMaxWidth().height(height.dp).background(ImageProvider(R.drawable.widget_card))
            .padding(horizontal = 5.dp), verticalAlignment = Alignment.Vertical.CenterVertically) {
            Image(ImageProvider(chip(row.scene)), row.label,
                GlanceModifier.width(3.dp).height((height - 10f).dp), contentScale = ContentScale.FillBounds)
            Column(GlanceModifier.defaultWeight().padding(start = 5.dp)) {
                Text(row.name, style = TextStyle(color = ink, fontSize = 12.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                Text(row.title, style = TextStyle(color = secondary, fontSize = 10.sp), maxLines = 1)
            }
        }
    }

    private fun chip(scene: WidgetScene) = when (scene) {
        WidgetScene.WORK -> R.drawable.widget_chip_work
        WidgetScene.UNIVERSITY -> R.drawable.widget_chip_university
        WidgetScene.FREE -> R.drawable.widget_chip_free
        WidgetScene.STREET -> R.drawable.widget_chip_street
    }

    private companion object {
        val ink = ColorProvider(Color(0xFF1F2A44))
        val secondary = ColorProvider(Color(0xFF33415F))
    }
}
