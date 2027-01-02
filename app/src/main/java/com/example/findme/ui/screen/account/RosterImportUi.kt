package com.example.findme.ui.screen.account

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.findme.domain.model.Roster
import com.example.findme.domain.model.RosterImport
import com.example.findme.domain.model.RosterPerson
import com.example.findme.domain.model.RosterShift
import com.example.findme.ui.components.SegmentedChoice
import com.example.findme.ui.components.SelectMenuField
import com.example.findme.ui.components.SelectMenuItem
import com.example.findme.ui.theme.CardBorder
import com.example.findme.ui.theme.FillPeach
import com.example.findme.ui.theme.FillViolet
import com.example.findme.ui.theme.InnerBg
import com.example.findme.ui.theme.OnFillPeach
import com.example.findme.ui.theme.OnFillViolet
import com.example.findme.ui.theme.TextMuted
import com.example.findme.ui.theme.TextSecondary
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** What the person says a code means; the hours stay empty until they are picked, since the roster does not have them. */
private data class CodeMeaning(val works: Boolean, val start: String = "", val end: String = "") {
    val shift: RosterShift? get() = if (works && start.isNotEmpty() && end.isNotEmpty()) RosterShift(start, end) else null
    val ready: Boolean get() = !works || shift != null
    fun saved() = shift?.let { "${it.start}-${it.end}" }.orEmpty()

    companion object {
        fun of(saved: String): CodeMeaning = saved.split('-').takeIf { it.size == 2 }?.let { CodeMeaning(true, it[0], it[1]) } ?: CodeMeaning(false)
    }
}

private val monthFormat = DateTimeFormatter.ofPattern("MMMM 'de' yyyy", Locale.forLanguageTag("es"))
private val dayFormat = DateTimeFormatter.ofPattern("d 'de' MMMM", Locale.forLanguageTag("es"))

/** Choosing one's row, saying what each code means and reviewing the month before saving it. */
@Composable
internal fun RosterImportSheet(roster: Roster, state: AccountState, actions: AccountActions, today: LocalDate, dismiss: () -> Unit) {
    val options = state.settings.options
    val ownerId = state.profile?.id.orEmpty()
    val draftId = rememberSaveable { UUID.randomUUID().toString() }
    var person by remember { mutableStateOf(RosterImport.findPerson(roster, options.rosterName)) }
    var meanings by remember {
        mutableStateOf(RosterImport.FREE_CODES.associateWith { CodeMeaning(false) } + options.rosterShifts.mapValues { CodeMeaning.of(it.value) })
    }
    var title by rememberSaveable { mutableStateOf("Trabajo") }
    var place by rememberSaveable { mutableStateOf(roster.place) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.busy, state.savedScheduleDraftId) {
        if (submitted && !state.busy && state.savedScheduleDraftId == draftId) dismiss()
    }
    Sheet(dismiss, "Rol de ${roster.month.format(monthFormat)}", "El PDF se lee en este teléfono. Near solo guarda tu nombre en el rol y tus turnos.",
        gesturesEnabled = false) {
        SelectMenuField("Tu nombre en el rol", person?.name ?: "Elige tu nombre", leading = Icons.Default.Person) { close ->
            roster.people.forEach { row ->
                SelectMenuItem(row.name, row == person, onClick = { person = row; close() })
            }
        }
        if (roster.incomplete > 0) Text(
            if (roster.incomplete == 1) "1 fila no se pudo leer completa y no aparece en la lista."
            else "${roster.incomplete} filas no se pudieron leer completas y no aparecen en la lista.",
            color = TextMuted, style = MaterialTheme.typography.bodySmall)
        if (roster.totalsMatch == false) FormProblem("Los totales de turnos del PDF no coinciden con la tabla. Revisa bien tus días antes de importar.")
        person?.let { chosen ->
            val codes = chosen.codes.distinct().sorted()
            codes.forEach { code ->
                CodeField(code, chosen.codes.count { it == code }, meanings[code]) { meanings = meanings + (code to it) }
            }
            Field(title, { title = it.take(120) }, "Nombre de la actividad")
            Field(place, { place = it.take(160) }, "Lugar (opcional)")
            RosterMonth(roster.month, chosen, meanings, today)
            val ready = codes.all { meanings[it]?.ready == true }
            val activities = if (!ready) emptyList() else RosterImport.activities(roster.month, chosen.codes,
                codes.mapNotNull { code -> meanings[code]?.shift?.let { code to it } }.toMap(), title, place, ownerId)
            val plan = if (ready) RosterImport.plan(state.schedules, roster.month, activities, ownerId, today) else null
            val over = roster.month.atEndOfMonth().isBefore(today)
            when {
                over -> FormProblem("Este rol es de un mes que ya terminó.")
                !ready -> Text("Indica las horas de cada código para continuar.", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                plan != null -> {
                    if (plan.clashes.isNotEmpty()) FormProblem("Se omitirán los turnos que coinciden con tu horario: " +
                        plan.clashes.joinToString(", ") { (shift, other) -> "${LocalDate.parse(shift.oneOffDate).format(dayFormat)} («${other.title}»)" } + ".")
                    if (plan.removed > 0) Text("Ya habías importado este mes: se quitarán ${plan.removed} turnos que ya no están en el rol.",
                        color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                    if (roster.month.atDay(1).isBefore(today)) Text("Los días que ya pasaron no cambian.",
                        color = TextMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
            state.error?.takeIf { submitted }?.let { FormProblem(it) }
            val count = plan?.save?.size ?: 0
            Button(onClick = {
                submitted = true
                actions.updateOptions { old -> old.copy(rosterName = chosen.name,
                    rosterShifts = old.rosterShifts + codes.associateWith { meanings.getValue(it).saved() }) }
                actions.importRoster(draftId, roster.month, activities)
            }, enabled = !state.busy && !over && plan?.isEmpty == false && title.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text(when {
                    state.busy -> "Importando…"
                    plan == null -> "Importar turnos"
                    plan.isEmpty && plan.clashes.isEmpty() && !over -> "Tu horario ya está al día"
                    count == 0 && plan.removed > 0 -> "Actualizar el mes"
                    count == 1 -> "Importar 1 turno"
                    else -> "Importar $count turnos"
                })
            }
        }
    }
}

@Composable
private fun CodeField(code: String, count: Int, meaning: CodeMeaning?, change: (CodeMeaning) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(InnerBg).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Código $code · ${if (count == 1) "1 día" else "$count días"}", fontWeight = FontWeight.SemiBold)
        SegmentedChoice(listOf(true, false), meaning?.works, { works ->
            change((meaning ?: CodeMeaning(true)).copy(works = works == true))
        }) { if (it == true) "Trabajo" else "Libre" }
        if (meaning?.works == true) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { TimeField(meaning.start.ifEmpty { "Elegir" }, { change(meaning.copy(start = it)) }, "Inicio") }
                Box(Modifier.weight(1f)) { TimeField(meaning.end.ifEmpty { "Elegir" }, { change(meaning.copy(end = it)) }, "Fin") }
            }
            if (meaning.shift?.endsNextDay == true) Text("Termina al día siguiente", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The month as in a calendar, with the code of each day, to compare it with the PDF at a glance. */
@Composable
private fun RosterMonth(month: YearMonth, person: RosterPerson, meanings: Map<String, CodeMeaning>, today: LocalDate) {
    val blanks = month.atDay(1).dayOfWeek.value - 1
    val cells: List<Int?> = List(blanks) { null } + (1..month.lengthOfMonth())
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("L", "M", "M", "J", "V", "S", "D").forEach {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(it, color = TextMuted, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        cells.chunked(7).forEach { week ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(7) { column ->
                    val day = week.getOrNull(column)
                    if (day == null) Box(Modifier.weight(1f)) else {
                        val code = person.codes[day - 1]
                        val meaning = meanings[code]
                        val night = meaning?.shift?.endsNextDay == true
                        val fill = when {
                            meaning?.works != true -> Color.Transparent
                            night -> FillViolet
                            else -> FillPeach
                        }
                        val ink = when {
                            meaning?.works != true -> TextMuted
                            night -> OnFillViolet
                            else -> OnFillPeach
                        }
                        val past = month.atDay(day).isBefore(today)
                        Column(Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (past) CardBorder.copy(alpha = .3f) else fill).padding(vertical = 4.dp)
                            .semantics(mergeDescendants = true) { contentDescription = "Día $day, código $code" },
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(day.toString(), color = if (past) TextMuted else ink, style = MaterialTheme.typography.labelSmall)
                            Text(code, color = if (past) TextMuted else ink, fontWeight = FontWeight.Bold, maxLines = 1,
                                style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}
