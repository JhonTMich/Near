package com.example.findme.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.findme.data.model.ActivityCategory
import com.example.findme.data.model.ScheduleDto
import com.example.findme.domain.model.formatScheduleTime
import com.example.findme.domain.model.continuesOn
import com.example.findme.ui.theme.*

@Composable
fun AccentIcon(icon: ImageVector, color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(color.copy(alpha = .13f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = color, modifier = Modifier.size(21.dp))
    }
}

@Composable
fun StatusPill(text: String, color: Color = MaterialTheme.colorScheme.primary, pulse: Boolean = false) {
    Surface(color = color.copy(alpha = .13f), shape = CircleShape, border = BorderStroke(1.dp, color.copy(alpha = .25f))) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (pulse) {
                val transition = rememberInfiniteTransition(label = "live")
                val opacity by transition.animateFloat(.4f, 1f, infiniteRepeatable(tween(1200), RepeatMode.Reverse), label = "liveDot")
                Box(Modifier.size(6.dp).graphicsLayer { alpha = opacity }.background(color, CircleShape))
            }
            Text(text, color = color, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * One activity of a day: its start in monospace with the line of the day under it, and a card with the
 * category, the room, the title and when it ends.
 */
@Composable
fun ActivityTimelineCard(schedule: ScheduleDto, active: Boolean, last: Boolean = false, displayDay: Int = schedule.dayOfWeek,
    compact: Boolean = false, customColor: androidx.compose.ui.graphics.Color? = null) {
    val category = ActivityCategory.fromKey(schedule.category, schedule.title)
    // The category paints the icon of every activity and the whole card of the one in progress.
    val fill = customColor ?: category.fillColor
    val ink = if (customColor != null) inkOn(customColor) else category.onFillColor
    val body = if (active) ink else TextPrimary
    val detail = if (active) ink else TextSecondary
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.width(48.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (schedule.continuesOn(displayDay)) "Desde ayer" else schedule.startTime.take(5),
                Modifier.padding(top = 16.dp), style = MonoLabel, color = if (active) TextPrimary else TextSecondary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (!last) Box(Modifier.padding(top = 8.dp, bottom = 2.dp).width(2.dp).weight(1f).background(CardBorder, CircleShape))
        }
        Surface(Modifier.weight(1f).padding(bottom = 4.dp), shape = RoundedCornerShape(22.dp),
            color = if (active) fill else CardBg, contentColor = body,
            border = if (active) null else BorderStroke(1.dp, CardBorder),
            shadowElevation = if (IsLightTheme && !active) 6.dp else 0.dp) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = if (compact) 12.dp else 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledIcon(category.icon, if (active) ink else fill, if (active) fill else ink)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Eyebrow(category.label, Modifier.weight(1f), color = detail)
                        if (active) Surface(color = ink, contentColor = fill, shape = RoundedCornerShape(10.dp)) {
                            Text("En curso", Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        }
                    }
                    Text(schedule.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = body)
                    val nextDay = if (schedule.endsNextDay && !schedule.continuesOn(displayDay)) " del día siguiente" else ""
                    Text(listOf("Hasta ${formatScheduleTime(schedule.endTime)}$nextDay", schedule.modality).filter { it.isNotBlank() }
                        .joinToString(" · "), color = detail, style = MaterialTheme.typography.bodySmall)
                    if (schedule.location.isNotBlank()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.LocationOn, null, tint = detail, modifier = Modifier.size(14.dp))
                        Text(schedule.location, style = MaterialTheme.typography.bodySmall, color = detail,
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
