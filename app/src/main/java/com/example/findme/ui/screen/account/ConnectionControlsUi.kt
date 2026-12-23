package com.example.findme.ui.screen.account

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.findme.data.model.AccountProfile
import com.example.findme.data.model.ConnectionPreference
import com.example.findme.data.model.ConnectionSignal
import com.example.findme.ui.components.FieldShape
import com.example.findme.ui.components.nearTextFieldColors
import com.example.findme.ui.components.nearSwitchColors
import com.example.findme.ui.theme.AppBackground
import com.example.findme.ui.theme.FillPeach
import com.example.findme.ui.theme.OnFillPeach
import com.example.findme.ui.theme.AppSurface
import com.example.findme.ui.theme.CardBorder
import com.example.findme.ui.theme.TextMuted
import com.example.findme.ui.theme.TextSecondary
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One received message with the recipient-only actions: mark as read and delete. */
@Composable
internal fun ReceivedSignalItem(signal: ConnectionSignal, sender: String, busy: Boolean, actions: AccountActions) {
    val unread = signal.readAt == null
    // A message nobody has read yet is a peach card with the words set large; once read it goes quiet.
    val ink = if (unread) OnFillPeach else LocalContentColor.current
    Surface(shape = RoundedCornerShape(22.dp),
        color = if (unread) FillPeach else AppBackground.copy(alpha = .3f), contentColor = ink,
        border = if (unread) null else BorderStroke(1.dp, CardBorder)) {
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (unread) "$sender · Nuevo" else sender, color = if (unread) ink else MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelMedium, fontWeight = if (unread) FontWeight.Bold else null)
        Text(signal.message, style = if (unread) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium,
            fontWeight = if (unread) FontWeight.Bold else null)
        signal.createdAt?.let { timestamp ->
            runCatching {
                Instant.parse(timestamp).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("HH:mm · d MMM", Locale.forLanguageTag("es")))
            }.getOrNull()?.let { Text(it, color = if (unread) ink else TextMuted, style = MaterialTheme.typography.labelSmall) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (unread) TextButton(onClick = { actions.markSignalRead(signal.id) }, enabled = !busy,
                colors = ButtonDefaults.textButtonColors(contentColor = ink)) {
                Icon(Icons.Default.DoneAll, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Marcar como leído")
            }
            TextButton(onClick = { actions.deleteSignal(signal.id) }, enabled = !busy) {
                Icon(Icons.Default.DeleteOutline, null, Modifier.size(16.dp), tint = if (unread) ink else TextMuted)
                Spacer(Modifier.width(6.dp)); Text("Borrar", color = if (unread) ink else TextMuted)
            }
        }
    }
    }
}

/** Private nickname, what to share with this person and whether to silence them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConnectionSettingsSheet(
    person: AccountProfile,
    current: ConnectionPreference,
    state: AccountState,
    actions: AccountActions,
    onDisconnect: () -> Unit,
    dismiss: () -> Unit
) {
    var nickname by rememberSaveable(person.id) { mutableStateOf(current.nickname.orEmpty()) }
    var scheduleMode by rememberSaveable(person.id) {
        mutableIntStateOf(if (current.availabilityOnly) 1 else if (current.shareSchedule) 0 else 2)
    }
    var shareStatus by rememberSaveable(person.id) { mutableStateOf(current.shareStatus) }
    var muted by rememberSaveable(person.id) { mutableStateOf(current.muted) }
    var submitted by remember { mutableStateOf(false) }
    LaunchedEffect(state.notice, state.busy) { if (submitted && !state.busy && state.notice == "Preferencias guardadas.") dismiss() }
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = AppSurface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = { BottomSheetDefaults.DragHandle(color = TextMuted.copy(alpha = .6f)) }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 22.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Tu conexión con ${person.displayName}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Solo tú ves estas opciones. Se aplican únicamente a esta persona.", color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(nickname, { nickname = it.take(40) }, label = { Text("Apodo (opcional)") },
                placeholder = { Text(person.displayName) }, singleLine = true,
                shape = FieldShape, modifier = Modifier.fillMaxWidth(), colors = nearTextFieldColors())
            Text("El apodo solo lo ves tú, en lugar de su nombre.", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
            Text("Qué compartes de tu horario", style = MaterialTheme.typography.titleSmall)
            Column {
                listOf("Horario completo", "Solo disponibilidad", "Horario privado").forEachIndexed { index, label ->
                    Row(Modifier.fillMaxWidth().selectable(scheduleMode == index, role = Role.RadioButton,
                        onClick = { scheduleMode = index }).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(scheduleMode == index, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(label)
                    }
                }
            }
            if (scheduleMode == 1) Text("Tu contacto puede buscar huecos en común. Los títulos y lugares de tu horario quedan privados.",
                color = TextSecondary, style = MaterialTheme.typography.bodySmall)
            PreferenceSwitch("Compartir mi estado", "Si lo desactivas, esta persona deja de ver tu estado compartido.", shareStatus) { shareStatus = it }
            val options = state.settings.options
            PreferenceSwitch("Favorito", "Aparece primero en este teléfono.", person.id in options.favorites) { favorite ->
                actions.updateOptions { it.copy(favorites = if (favorite) it.favorites + person.id else it.favorites - person.id) }
            }
            val expires = options.mutedUntil[person.id]?.takeIf { it > System.currentTimeMillis() }
            Text(expires?.let { "Silenciado hasta " + Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("dd/MM HH:mm")) } ?: "Silenciar temporalmente en este teléfono",
                style = MaterialTheme.typography.titleSmall)
            FlowRow {
                listOf(1, 8, 24, 0).forEach { hours ->
                    TextButton(onClick = {
                        val until = System.currentTimeMillis() + hours * 3_600_000L
                        actions.updateOptions { it.copy(mutedUntil = if (hours == 0) it.mutedUntil - person.id
                            else it.mutedUntil + (person.id to until)) }
                    }) { Text(if (hours == 0) "Reanudar" else "$hours h") }
                }
            }
            PreferenceSwitch("Silenciar avisos", "No recibirás notificaciones de sus mensajes ni de sus cambios de estado.", muted) { muted = it }
            Button(onClick = {
                submitted = true
                actions.saveConnectionPreference(current.copy(nickname = nickname.trim().ifEmpty { null },
                    shareSchedule = scheduleMode == 0, availabilityOnly = scheduleMode == 1,
                    shareStatus = shareStatus, muted = muted))
            }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Guardar") }
            if (submitted) state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = onDisconnect, enabled = !state.busy) {
                Text("Desvincular a ${person.displayName}", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun PreferenceSwitch(title: String, description: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(description, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = null, colors = nearSwitchColors())
    }
}
