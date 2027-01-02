package com.example.findme.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The whole app is either dark or light; there are no intermediate accents. */
enum class AppTheme(val label: String) { Dark("Oscuro"), Light("Claro") }
enum class AccountAlert { Activities, Statuses, Messages }

@Serializable
data class QuickStatus(val text: String, val minutes: Long) {
    companion object {
        val durations = listOf(30L, 60L, 120L, 240L)
    }
}
/** Device preferences, kept separate for each account and edited atomically. */
@Serializable
data class PersonalOptions(
    val preview: Int = 15,
    val ringSeconds: Int = 120,
    val late: Boolean = true,
    val departure: Boolean = true,
    val skipAtDestination: Boolean = false,
    val privateAlarms: Boolean = false,
    val minimumAttendance: Int = 80,
    val firstSeen: Map<String, Long> = emptyMap(),
    val favorites: Set<String> = emptySet(),
    val mutedUntil: Map<String, Long> = emptyMap(),
    val quiet: Boolean = false,
    val quietFrom: String = "22:00",
    val quietUntil: String = "07:00",
    val colors: Map<String, String> = emptyMap(),
    val activityRules: Map<String, List<KindReminder>> = emptyMap(),
    val pausedDay: String? = null,
    val skipped: Map<String, Long> = emptyMap(),
    val snoozes: Map<String, Long> = emptyMap(),
    /** The person's own name in the work roster, to find their row again next month. */
    val rosterName: String = "",
    /** Hours of each roster code as "HH:mm-HH:mm"; empty for a code that is a day off. */
    val rosterShifts: Map<String, String> = emptyMap()
) {
    fun silenced(person: String, now: java.time.ZonedDateTime = java.time.ZonedDateTime.now()): Boolean {
        if ((mutedUntil[person] ?: 0L) > now.toInstant().toEpochMilli()) return true
        if (!quiet) return false
        val time = now.toLocalTime()
        val from = java.time.LocalTime.parse(quietFrom)
        val until = java.time.LocalTime.parse(quietUntil)
        return if (from < until) time >= from && time < until else time >= from || time < until
    }
}

data class AccountSettings(
    val activities: Boolean = true,
    val statuses: Boolean = true,
    val messages: Boolean = true,
    val theme: AppTheme = AppTheme.Dark,
    /** Enables the configured reminders and the late arrival warning. */
    val reminders: Boolean = false,
    /** The saved lead time and delivery mode for each activity type and modality. */
    val kindReminders: Map<ReminderKind, KindReminder> = emptyMap(),
    /** A system alarm sound chosen by the person; null follows Android's default alarm sound. */
    val alarmSound: String? = null,
    val alarmVibrate: Boolean = true,
    /** How long "Posponer" waits before ringing again: from 1 to 180 minutes. */
    val alarmSnoozeMinutes: Int = ALARM_SNOOZE_CHOICES.first(),
    /** Shares «En la calle» outside every saved place; off because it tells people when you are out. */
    val streetStatus: Boolean = false,
    /** Keeps your attendance to university and work activities; off until the person turns it on. */
    val attendance: Boolean = false,
    /** "yyyy-MM-dd" from which attendance counts, so the dates before turning it on are never missed. */
    val attendanceSince: String? = null,
    val quickStatuses: List<QuickStatus> = emptyList(),
    val options: PersonalOptions = PersonalOptions()
) {
    /** How and when to remind of [kind]: a class on campus an hour before, a virtual one not at all. */
    fun reminderFor(kind: ReminderKind): KindReminder =
        kindReminders[kind]?.takeIf { kind != ReminderKind.FREE && it.minutes > 0 } ?: KindReminder(0, false)
    fun rules(schedule: com.example.findme.data.model.ScheduleDto) =
        options.activityRules[schedule.id] ?: listOf(reminderFor(ReminderKind.of(schedule))).filter { it.minutes > 0 }

    /** True when some kind rings as an alarm, so the sound, vibration and snooze matter. */
    val anyAlarm: Boolean get() = ReminderKind.configurable.any { reminderFor(it).alarm } ||
        options.activityRules.values.any { rules -> rules.any { it.alarm } }
}

/** [minutes] before the start, 0 for no reminder; [alarm] rings (loud, full screen) instead of notifying. */
@Serializable
data class KindReminder(val minutes: Int, val alarm: Boolean)

/**
 * The kinds of activity that can each have their own reminder. Classes and work tell apart whether you
 * have to travel (presencial) or not (virtual), since that is what changes how early you need the warning.
 */
enum class ReminderKind(val key: String, val label: String) {
    UNIVERSITY_ONSITE("university_onsite", "Clases presenciales"),
    UNIVERSITY_VIRTUAL("university_virtual", "Clases virtuales"),
    WORK_ONSITE("work_onsite", "Trabajo presencial"),
    WORK_VIRTUAL("work_virtual", "Trabajo remoto"),
    FREE("free", "Tiempo libre");

    companion object {
        val configurable = entries.filter { it != FREE }

        fun of(category: String?, modality: String?): ReminderKind {
            val virtual = modality?.trim()?.lowercase() == "virtual"
            return when (category?.trim()?.lowercase()) {
                "work" -> if (virtual) WORK_VIRTUAL else WORK_ONSITE
                "free", "meal" -> FREE
                else -> if (virtual) UNIVERSITY_VIRTUAL else UNIVERSITY_ONSITE
            }
        }
        fun of(schedule: com.example.findme.data.model.ScheduleDto) = of(schedule.category, schedule.modality)
    }
}

private val legacyReminderChoices = listOf(10, 30, 60)
/** Lead times offered for each kind of activity; 0 turns that kind's reminder off. */
val KIND_REMINDER_CHOICES = listOf(0, 10, 15, 30, 60, 120)
val ALARM_SNOOZE_CHOICES = listOf(5, 10, 15)

class AccountSettingsRepository(context: Context) {
    private val store = context.applicationContext.dataStore
    private val themeKey = stringPreferencesKey("app_theme")
    private fun alertKey(id: String, alert: AccountAlert) = booleanPreferencesKey("account_${id}_${alert.name}")
    private fun optionsKey(id: String) = stringPreferencesKey("account_${id}_options")
    private fun options(id: String, prefs: Preferences) = prefs[optionsKey(id)]?.let {
        runCatching { Json { ignoreUnknownKeys = true }.decodeFromString<PersonalOptions>(it) }.getOrNull()
    } ?: PersonalOptions()

    suspend fun updateOptions(id: String, edit: (PersonalOptions) -> PersonalOptions) {
        store.edit { prefs ->
            val updated = edit(options(id, prefs))
            require(updated.activityRules.values.all { list ->
                list.all { it.minutes in 1..180 } && list.distinctBy { it.minutes }.size == list.size
            })
            prefs[optionsKey(id)] = Json.encodeToString(updated)
        }
    }
    private fun remindersKey(id: String) = booleanPreferencesKey("account_${id}_Reminders")
    private fun reminderMinutesKey(id: String) = intPreferencesKey("account_${id}_reminder_minutes")
    private fun alarmKey(id: String) = booleanPreferencesKey("account_${id}_reminder_alarm")
    private fun explicitRemindersKey(id: String) = booleanPreferencesKey("account_${id}_explicit_reminders")
    private fun kindMinutesKey(id: String, kind: ReminderKind) = intPreferencesKey("account_${id}_reminder_minutes_${kind.key}")
    private fun kindAlarmKey(id: String, kind: ReminderKind) = booleanPreferencesKey("account_${id}_reminder_alarm_${kind.key}")
    private fun alarmSoundKey(id: String) = stringPreferencesKey("account_${id}_alarm_sound")
    private fun alarmVibrateKey(id: String) = booleanPreferencesKey("account_${id}_alarm_vibrate")
    private fun alarmSnoozeKey(id: String) = intPreferencesKey("account_${id}_alarm_snooze")
    private fun streetKey(id: String) = booleanPreferencesKey("account_${id}_street_status")
    private fun attendanceKey(id: String) = booleanPreferencesKey("account_${id}_attendance")
    private fun attendanceSinceKey(id: String) = stringPreferencesKey("account_${id}_attendance_since")
    private fun quickStatusKey(id: String) = stringPreferencesKey("account_${id}_quick_statuses")
    private fun readQuickStatuses(value: String?): List<QuickStatus> =
        value?.let { runCatching { Json.decodeFromString<List<QuickStatus>>(it) }.getOrNull() }.orEmpty()

    suspend fun saveQuickStatus(id: String, status: QuickStatus) {
        require(status.text.isNotBlank() && status.text.length <= 120 && status.minutes in QuickStatus.durations)
        store.edit { prefs ->
            val previous = readQuickStatuses(prefs[quickStatusKey(id)])
            prefs[quickStatusKey(id)] = Json.encodeToString((listOf(status) + previous.filterNot {
                it.text.equals(status.text, ignoreCase = true)
            }).take(6))
        }
    }

    suspend fun deleteQuickStatus(id: String, text: String) {
        store.edit { prefs ->
            val previous = readQuickStatuses(prefs[quickStatusKey(id)])
            prefs[quickStatusKey(id)] = Json.encodeToString(previous.filterNot { it.text == text })
        }
    }

    private fun theme(value: String?) = AppTheme.entries.find { it.name == value } ?: AppTheme.Dark
    val theme = store.data.map { theme(it[themeKey]) }.distinctUntilChanged()
    fun settings(id: String) = store.data.map { prefs -> AccountSettings(
        options = options(id, prefs),
        activities = prefs[alertKey(id, AccountAlert.Activities)] ?: true,
        statuses = prefs[alertKey(id, AccountAlert.Statuses)] ?: true,
        messages = prefs[alertKey(id, AccountAlert.Messages)] ?: true,
        theme = theme(prefs[themeKey]),
        reminders = prefs[remindersKey(id)] ?: false,
        kindReminders = readKindReminders(id, prefs),
        alarmSound = prefs[alarmSoundKey(id)]?.takeIf { it.isNotBlank() },
        alarmVibrate = prefs[alarmVibrateKey(id)] ?: true,
        alarmSnoozeMinutes = prefs[alarmSnoozeKey(id)]?.takeIf { it in 1..180 } ?: ALARM_SNOOZE_CHOICES.first(),
        streetStatus = prefs[streetKey(id)] ?: false,
        attendance = prefs[attendanceKey(id)] ?: false,
        attendanceSince = prefs[attendanceSinceKey(id)],
        quickStatuses = readQuickStatuses(prefs[quickStatusKey(id)])
    ) }.distinctUntilChanged()
    suspend fun setAlert(id: String, alert: AccountAlert, enabled: Boolean) {
        store.edit { it[alertKey(id, alert)] = enabled }
    }
    private fun readKindReminders(id: String, prefs: Preferences): Map<ReminderKind, KindReminder> {
        val legacyDefaults = if (prefs[explicitRemindersKey(id)] != true &&
            (prefs[remindersKey(id)] != null || prefs[reminderMinutesKey(id)] != null ||
                prefs[alarmKey(id)] != null || ReminderKind.entries.any { prefs[kindMinutesKey(id, it)] != null })
        ) {
            val minutes = prefs[reminderMinutesKey(id)]?.takeIf { it in legacyReminderChoices } ?: legacyReminderChoices.first()
            KindReminder(minutes, prefs[alarmKey(id)] ?: false)
        } else null

        return ReminderKind.configurable.mapNotNull { kind ->
            val minutes = prefs[kindMinutesKey(id, kind)]?.takeIf { it in 0..180 }
            val reminder = minutes?.let { KindReminder(it, prefs[kindAlarmKey(id, kind)] ?: false) } ?: legacyDefaults
            reminder?.takeIf { it.minutes > 0 }?.let { kind to it }
        }.toMap()
    }

    /** Keep existing rules when changing settings for the first time after upgrading. */
    private fun MutablePreferences.useExplicitReminders(id: String) {
        if (this[explicitRemindersKey(id)] == true) return
        readKindReminders(id, this).forEach { (kind, reminder) ->
            this[kindMinutesKey(id, kind)] = reminder.minutes
            this[kindAlarmKey(id, kind)] = reminder.alarm
        }
        this[explicitRemindersKey(id)] = true
    }

    suspend fun setReminders(id: String, enabled: Boolean) {
        store.edit {
            it.useExplicitReminders(id)
            it[remindersKey(id)] = enabled
            if (!enabled) it[optionsKey(id)] = Json.encodeToString(options(id, it).copy(snoozes = emptyMap()))
        }
    }
    suspend fun setKindReminder(id: String, kind: ReminderKind, reminder: KindReminder) {
        require(kind in ReminderKind.configurable)
        require(reminder.minutes in 0..180)
        store.edit {
            it.useExplicitReminders(id)
            it[kindMinutesKey(id, kind)] = reminder.minutes
            it[kindAlarmKey(id, kind)] = reminder.alarm
            if (reminder.minutes > 0 && it[remindersKey(id)] == null) it[remindersKey(id)] = true
        }
    }
    /** [uri] null goes back to Android's default alarm sound. */
    suspend fun setAlarmSound(id: String, uri: String?) {
        store.edit { if (uri.isNullOrBlank()) it.remove(alarmSoundKey(id)) else it[alarmSoundKey(id)] = uri }
    }
    suspend fun setAlarmVibrate(id: String, enabled: Boolean) { store.edit { it[alarmVibrateKey(id)] = enabled } }
    suspend fun setAlarmSnoozeMinutes(id: String, minutes: Int) {
        require(minutes in 1..180)
        store.edit { it[alarmSnoozeKey(id)] = minutes }
    }
    suspend fun setStreetStatus(id: String, enabled: Boolean) { store.edit { it[streetKey(id)] = enabled } }
    /** Turning it on the first time starts counting from [today]; later it keeps the original start. */
    suspend fun setAttendance(id: String, enabled: Boolean, today: String) {
        store.edit {
            it[attendanceKey(id)] = enabled
            if (enabled && it[attendanceSinceKey(id)] == null) it[attendanceSinceKey(id)] = today
        }
    }
    suspend fun setTheme(value: AppTheme) { store.edit { it[themeKey] = value.name } }
}
