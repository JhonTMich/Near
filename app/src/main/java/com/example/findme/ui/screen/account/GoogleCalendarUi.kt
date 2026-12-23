package com.example.findme.ui.screen.account

import android.Manifest
import android.content.Context
import android.content.Intent
import android.database.SQLException
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Event
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.example.findme.data.local.GoogleCalendar
import com.example.findme.data.local.GoogleCalendarEvent
import com.example.findme.data.local.GoogleCalendarSource
import com.example.findme.ui.components.NearCard
import com.example.findme.ui.theme.TextSecondary
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException

internal class GoogleCalendarConnection(context: Context, private val ownerId: String?) {
    val source = GoogleCalendarSource(context)
    private val preferences = context.getSharedPreferences("google_calendar", Context.MODE_PRIVATE)

    var hasPermission by mutableStateOf(false)
        private set
    var available by mutableStateOf<List<GoogleCalendar>?>(null)
        private set
    var unavailable by mutableStateOf(false)
        private set
    var selected by mutableStateOf(ownerId?.let { preferences.getStringSet(it, null) }
        .orEmpty().mapNotNull(String::toLongOrNull).toSet())
        private set
    var revision by mutableIntStateOf(0)
        private set
    var permissionRevision by mutableIntStateOf(0)
        private set

    fun refreshPermission() {
        permissionRevision++
    }

    fun select(id: Long, enabled: Boolean) {
        val key = ownerId ?: return
        selected = if (enabled) selected + id else selected - id
        preferences.edit { putStringSet(key, selected.map(Long::toString).toSet()) }
    }

    suspend fun observe() {
        hasPermission = ownerId != null && source.hasPermission()
        if (!hasPermission) {
            available = null
            unavailable = false
            return
        }
        readCalendar {
            source.changes().collect {
                val result = readCalendar { source.calendars() }
                available = result
                unavailable = result == null
                revision++
            }
        } ?: run {
            available = null
            unavailable = true
        }
    }
}

@Composable
internal fun rememberGoogleCalendar(ownerId: String?): GoogleCalendarConnection {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val calendar = remember(context, ownerId) { GoogleCalendarConnection(context, ownerId) }
    LaunchedEffect(lifecycle, calendar, calendar.permissionRevision) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { calendar.observe() }
    }
    return calendar
}

internal data class GoogleCalendarEventRead(val events: List<GoogleCalendarEvent> = emptyList(), val failed: Boolean = false)

@Composable
internal fun googleCalendarEvents(
    calendar: GoogleCalendarConnection,
    firstDay: LocalDate,
    until: LocalDate,
    zone: ZoneId,
): GoogleCalendarEventRead {
    val allowed = remember(calendar.available, calendar.selected) {
        calendar.available.orEmpty().map { it.id }.filter { it in calendar.selected }.toSet()
    }
    var result by remember(calendar, allowed, firstDay, until, zone) { mutableStateOf(GoogleCalendarEventRead()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(calendar, allowed, firstDay, until, zone, calendar.revision, lifecycle) {
        if (allowed.isNotEmpty()) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val events = readCalendar { calendar.source.events(allowed, firstDay, until, zone) }
            result = if (events == null) GoogleCalendarEventRead(failed = true) else GoogleCalendarEventRead(events)
        }
    }
    return result
}

private suspend fun <T : Any> readCalendar(read: suspend () -> T): T? = try {
    read()
} catch (_: SecurityException) {
    null
} catch (_: IllegalArgumentException) {
    null
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: IllegalStateException) {
    null
} catch (_: SQLException) {
    null
}

@Composable
internal fun GoogleCalendarSettings(calendar: GoogleCalendarConnection) {
    val context = LocalContext.current
    var denied by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        calendar.refreshPermission()
    }
    Text(
        "Elige qué calendarios de Google mostrar en Hoy y Horario. Near solo los lee en este teléfono.",
        style = MaterialTheme.typography.bodyMedium,
        color = TextSecondary,
    )
    when {
        !calendar.hasPermission -> {
            Button(onClick = { request.launch(Manifest.permission.READ_CALENDAR) }) { Text("Permitir lectura") }
            if (denied) TextButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
            }) { Text("Abrir ajustes de Android") }
        }
        calendar.unavailable -> Text("No se pudieron leer los calendarios de este teléfono.")
        calendar.available == null -> Text("Buscando calendarios de Google…")
        calendar.available.isNullOrEmpty() ->
            Text("Activa la sincronización de Calendar en tu cuenta de Google y comprueba que el calendario esté visible en el teléfono.")
        else -> calendar.available.orEmpty().forEach { item ->
            val checked = item.id in calendar.selected
            Row(
                Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) { calendar.select(item.id, it) }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Checkbox(checked, onCheckedChange = null)
                Column(Modifier.weight(1f)) {
                    Text(item.name.ifBlank { "Calendario de Google" })
                    Text(item.account, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private val calendarHour = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

@Composable
internal fun GoogleCalendarEventCard(event: GoogleCalendarEvent, day: LocalDate, zone: ZoneId) {
    val window = event.window(zone)
    val formatEnd = when {
        window.end == day.plusDays(1).atStartOfDay(zone) -> "24:00"
        window.end.toLocalDate() > day -> "Continúa mañana"
        else -> window.end.format(calendarHour)
    }
    val formatStart = if (window.start.toLocalDate() < day) "Desde otro día" else window.start.format(calendarHour)
    val time = when {
        event.allDay -> "Todo el día"
        window.start == window.end -> formatStart
        else -> "$formatStart – $formatEnd"
    }
    NearCard(padding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.Event, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(event.title, style = MaterialTheme.typography.titleMedium)
                Text("$time · Google Calendar", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                event.location?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TextSecondary) }
            }
        }
    }
}
