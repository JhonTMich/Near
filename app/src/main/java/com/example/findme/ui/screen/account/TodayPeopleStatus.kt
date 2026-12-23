package com.example.findme.ui.screen.account

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import com.example.findme.ui.theme.CardBg
import com.example.findme.ui.theme.CardBorder
import com.example.findme.ui.theme.FillMint
import com.example.findme.ui.theme.FillRose
import com.example.findme.ui.theme.FillViolet
import com.example.findme.ui.theme.OnFillMint
import com.example.findme.ui.theme.OnFillRose
import com.example.findme.ui.theme.OnFillViolet
import com.example.findme.ui.theme.TextPrimary
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.findme.data.model.AccountProfile
import com.example.findme.data.model.ActivityCategory
import com.example.findme.domain.model.UserCurrentStatus
import com.example.findme.ui.components.ProfileAvatar
import com.example.findme.ui.theme.AccentContainer
import com.example.findme.ui.theme.BusyInk
import com.example.findme.ui.theme.BusySurface
import com.example.findme.ui.theme.FreeInk
import com.example.findme.ui.theme.FreeSurface
import com.example.findme.ui.theme.InnerBg
import com.example.findme.ui.theme.TextSecondary
import java.time.Instant

@Composable
internal fun TodayPeopleStatus(
    people: List<AccountProfile>,
    state: AccountState,
    now: Instant,
    onOpenPerson: (AccountProfile) -> Unit,
    modifier: Modifier = Modifier
) {
    val schedules = remember(state.othersSchedules) { state.othersSchedules.groupBy { it.userId } }
    val statuses = remember(state.othersStatuses) { state.othersStatuses.groupBy { it.userId } }
    LazyRow(modifier.testTag("near-today-people"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(people, key = { it.id }) { person ->
            val current = if (state.selectedPerson?.id == person.id) contactStatus(person, state, at = now)
            else contactStatus(person, state, schedules[person.id].orEmpty(), statuses[person.id].orEmpty(), now)
            TodayPerson(state.controls.nameOf(person), current, enabled = !state.busy) { onOpenPerson(person) }
        }
    }
}

@Composable
private fun TodayPerson(name: String, status: UserCurrentStatus, enabled: Boolean, onClick: () -> Unit) {
    val tileWidth = 96.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val (label, ink, bubble) = when (status) {
        is UserCurrentStatus.FreeTime -> Triple("Libre", FreeInk, FreeSurface)
        is UserCurrentStatus.InClass -> {
            val activity = when (ActivityCategory.fromKey(status.currentSchedule.category, status.currentSchedule.title)) {
                ActivityCategory.WORK -> "Trabajando"
                ActivityCategory.UNIVERSITY -> "Clase"
                ActivityCategory.FREE -> "Ocupado"
            }
            Triple(if (status.onTheWay) "En camino" else activity, BusyInk, BusySurface)
        }
        is UserCurrentStatus.Override -> Triple(status.customLocation, MaterialTheme.colorScheme.primary, AccentContainer)
        is UserCurrentStatus.Error, is UserCurrentStatus.Loading -> Triple("Sin estado", TextSecondary, InnerBg)
    }
    // A tile per person: the avatar takes the colour of what they are doing, the pill says it.
    val fill = when (status) {
        is UserCurrentStatus.FreeTime -> FillMint
        is UserCurrentStatus.InClass -> FillRose
        is UserCurrentStatus.Override -> FillViolet
        else -> null
    }
    val avatarInk = when (status) {
        is UserCurrentStatus.FreeTime -> OnFillMint
        is UserCurrentStatus.InClass -> OnFillRose
        is UserCurrentStatus.Override -> OnFillViolet
        else -> null
    }
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.width(tileWidth).clip(shape).background(CardBg).border(1.dp, CardBorder, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        ProfileAvatar(name, Modifier.size(40.dp).clearAndSetSemantics {}, fill = fill, ink = avatarInk)
        Text(name, color = TextPrimary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, color = ink, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.background(bubble, CircleShape).padding(horizontal = 8.dp, vertical = 4.dp))
    }
}
