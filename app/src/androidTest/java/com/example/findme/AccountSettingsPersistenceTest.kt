package com.example.findme

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.test.platform.app.InstrumentationRegistry
import com.example.findme.data.local.*
import com.example.findme.data.model.ScheduleDto
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class AccountSettingsPersistenceTest {
    @Test fun scheduleDraftsRemainLocalAndAccountScoped() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val owner = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        val activity = ScheduleDto("draft-activity", dayOfWeek = 3, startTime = "10:00", endTime = "11:00",
            title = "Actividad sin publicar", location = "")
        val draft = ScheduleDraft("draft", null, listOf(activity))
        try {
            ScheduleDraftStore.save(context, owner, draft)
            assertEquals(listOf(draft), ScheduleDraftStore.observe(context, owner).first())
            assertTrue(ScheduleDraftStore.observe(context, other).first().isEmpty())
            val updated = draft.copy(activities = listOf(activity.copy(title = "Título corregido")))
            ScheduleDraftStore.save(context, owner, updated)
            assertEquals(listOf(updated), ScheduleDraftStore.observe(context, owner).first())
            ScheduleDraftStore.remove(context, owner, draft.id)
            assertTrue(ScheduleDraftStore.observe(context, owner).first().isEmpty())
        } finally {
            ScheduleDraftStore.clear(context, owner)
        }
    }

    @Test fun personalizedAndSkippedRemindersSurviveReload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val owner = UUID.randomUUID().toString()
        val store = AccountSettingsRepository(context)
        val rules = listOf(KindReminder(85, true), KindReminder(180, false))
        store.setKindReminder(owner, ReminderKind.WORK_ONSITE, rules.first())
        store.updateOptions(owner) { it.copy(activityRules = mapOf("a" to rules), skipped = mapOf("key" to 100L)) }
        val restored = AccountSettingsRepository(context).settings(owner).first()
        assertEquals(rules, restored.options.activityRules["a"])
        assertEquals(85, restored.reminderFor(ReminderKind.WORK_ONSITE).minutes)
        assertEquals(100L, restored.options.skipped["key"])
        assertTrue(store.settings(UUID.randomUUID().toString()).first().options.skipped.isEmpty())
    }

    @Test fun firstRuleOnlyEnablesItsOwnTypeAndCanBeRemoved() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AccountSettingsRepository(context)
        val owner = "settings-rules-${UUID.randomUUID()}"
        val kind = ReminderKind.WORK_VIRTUAL
        try {
            assertTrue(repository.settings(owner).first().kindReminders.isEmpty())
            repository.setKindReminder(owner, kind, KindReminder(15, true))
            val saved = repository.settings(owner).first()
            assertTrue(saved.reminders)
            assertEquals(mapOf(kind to KindReminder(15, true)), saved.kindReminders)

            repository.setReminders(owner, false)
            repository.setKindReminder(owner, kind, KindReminder(0, false))
            val removed = repository.settings(owner).first()
            assertFalse(removed.reminders)
            assertTrue(removed.kindReminders.isEmpty())
        } finally {
            context.dataStore.edit { prefs -> prefs.asMap().keys.filter { it.name.startsWith("account_${owner}_") }.forEach { prefs.remove(it) } }
        }
    }

    @Test fun olderDefaultsAndOverridesArePreservedDuringFirstEdit() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AccountSettingsRepository(context)
        val owner = "settings-legacy-rules-${UUID.randomUUID()}"
        try {
            context.dataStore.edit {
                it[booleanPreferencesKey("account_${owner}_Reminders")] = true
                it[intPreferencesKey("account_${owner}_reminder_minutes")] = 30
                it[booleanPreferencesKey("account_${owner}_reminder_alarm")] = true
                it[intPreferencesKey("account_${owner}_reminder_minutes_university_virtual")] = 0
                it[intPreferencesKey("account_${owner}_reminder_minutes_work_virtual")] = 15
                it[intPreferencesKey("account_${owner}_reminder_minutes_free")] = 10
            }
            val expected = mapOf(
                ReminderKind.UNIVERSITY_ONSITE to KindReminder(30, true),
                ReminderKind.WORK_ONSITE to KindReminder(30, true),
                ReminderKind.WORK_VIRTUAL to KindReminder(15, false)
            )
            assertEquals(expected, repository.settings(owner).first().kindReminders)
            repository.setKindReminder(owner, ReminderKind.WORK_ONSITE, KindReminder(0, false))
            assertEquals(expected - ReminderKind.WORK_ONSITE, repository.settings(owner).first().kindReminders)
        } finally {
            context.dataStore.edit { prefs -> prefs.asMap().keys.filter { it.name.startsWith("account_${owner}_") }.forEach { prefs.remove(it) } }
        }
    }

    @Test fun settingsPersistAndNotificationChoicesAreIsolatedByAccount() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AccountSettingsRepository(context)
        val owner = "settings-local-test-owner"
        val other = "settings-local-test-other"
        val previous = repository.settings(owner).first()
        val otherPrevious = repository.settings(other).first()
        try {
            repository.setAlert(owner, AccountAlert.Messages, false)
            repository.setAlert(owner, AccountAlert.Activities, false)
            repository.setTheme(AppTheme.Light)
            val restored = AccountSettingsRepository(context).settings(owner).first()
            assertFalse(restored.messages)
            assertFalse(restored.activities)
            assertEquals(AppTheme.Light, restored.theme)
            assertEquals(otherPrevious.messages, repository.settings(other).first().messages)
            assertEquals(otherPrevious.activities, repository.settings(other).first().activities)
        } finally {
            repository.setAlert(owner, AccountAlert.Messages, previous.messages)
            repository.setAlert(owner, AccountAlert.Activities, previous.activities)
            repository.setTheme(previous.theme)
        }
    }
}
