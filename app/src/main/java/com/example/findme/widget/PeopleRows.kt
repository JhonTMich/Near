package com.example.findme.widget

import com.example.findme.data.model.AccountProfile
import com.example.findme.data.model.ScheduleDto
import com.example.findme.data.model.StatusOverrideDto
import java.time.Instant
import java.time.ZoneId

/** One line of the "Tu gente" widget. */
data class PersonRow(val id: String, val name: String, val label: String, val title: String, val scene: WidgetScene, val busy: Boolean)

object PeopleRows {
    /**
     * Everyone connected except the owner, busy people first (they are the ones worth a glance), then by name.
     * Each person's status is computed in their own zone, as in the single-person widget.
     */
    fun build(owner: String, profiles: List<AccountProfile>, schedules: List<ScheduleDto>, statuses: List<StatusOverrideDto>,
              now: Instant): List<PersonRow> = profiles.filter { it.id != owner }.map { person ->
        val zone = runCatching { ZoneId.of(person.timezone) }.getOrDefault(ZoneId.systemDefault())
        val status = widgetStatus(person.displayName, schedules.filter { it.userId == person.id },
            statuses.filter { it.userId == person.id }, now.atZone(zone))
        PersonRow(person.id, person.displayName, status.label, status.title, status.scene, !status.free)
    }.sortedWith(compareBy<PersonRow>({ !it.busy }, { it.name.lowercase() }))
}

internal class PeopleWidgetLayout(fontScale: Float) {
    private val scale = fontScale.coerceAtLeast(1f)
    val headerHeight = maxOf(26f, 18f * scale)
    val rowHeight = 28f * scale
    val footerHeight = 13f * scale

    // Leave room for the outer padding, the gap below the header, and space between rows.
    fun capacity(height: Float): Int = if (height >= 15f + headerHeight + 2 * rowHeight + footerHeight) 2 else 1
}
