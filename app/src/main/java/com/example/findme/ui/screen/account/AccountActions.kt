package com.example.findme.ui.screen.account

import com.example.findme.data.model.AccountProfile
import com.example.findme.data.model.ConnectionPreference
import com.example.findme.data.model.QuickMessage
import com.example.findme.data.model.ScheduleDto
import com.example.findme.data.model.ScheduleException
import com.example.findme.data.model.SharedSchedules
import com.example.findme.data.local.AccountAlert
import com.example.findme.data.local.AppTheme

/** UI actions kept separate so the account screens can be previewed without a live session. */
interface AccountActions {
    fun refresh() {}
    fun login(username: String, password: String) {}
    fun requestPasswordReset(email: String) {}
    fun setRecoveredPassword(password: String, confirmation: String) {}
    fun cancelPasswordRecovery() {}
    fun register(name: String, email: String, username: String, password: String, confirmation: String) {}
    fun resendConfirmation(email: String) {}
    fun finishRegistration() {}
    fun logout() {}
    fun saveProfile(name: String, username: String) {}
    fun setAlert(alert: AccountAlert, enabled: Boolean) {}
    fun setTheme(theme: AppTheme) {}
    fun updateOptions(edit: (com.example.findme.data.local.PersonalOptions) -> com.example.findme.data.local.PersonalOptions) {}
    fun setReminders(enabled: Boolean) {}
    /** How early, and whether as a notification or an alarm, to remind of one kind of activity. */
    fun setKindReminder(kind: com.example.findme.data.local.ReminderKind, reminder: com.example.findme.data.local.KindReminder) {}
    /** A system sound picked with Android's sound picker; null goes back to the default alarm. */
    fun setAlarmSound(uri: String?) {}
    fun setAlarmVibrate(enabled: Boolean) {}
    fun setAlarmSnoozeMinutes(minutes: Int) {}
    /** Rings the alarm now with the chosen sound, so the person can hear it before relying on it. */
    fun testAlarm() {}
    fun scheduleAlarmTest() {}
    fun saveSchedules(draftId: String, activities: List<ScheduleDto>) {}
    fun addProtectedTime(draftId: String, day: Int, start: String, end: String) {}
    fun deleteProtectedTime(id: String) {}
    fun saveScheduleDraft(draft: com.example.findme.data.local.ScheduleDraft) {}
    fun discardScheduleDraft(id: String) {}
    fun changeScheduleOccurrence(draftId: String, id: String, originalDate: String, change: ScheduleException?) {}
    /** Ends the activity in progress at the current minute, only for this date. */
    fun endActivityNow(id: String, originalDate: String) {}
    fun undoDelete(id: String) {}
    fun deleteSchedule(id: String) {}
    fun importSchedules(draftId: String, activities: List<ScheduleDto>) {}
    /** Makes [month] match the shifts of a roster, replacing those of an earlier import from today on. */
    fun importRoster(draftId: String, month: java.time.YearMonth, activities: List<ScheduleDto>) {}
    /** [start] and [end] are inclusive "yyyy-MM-dd" dates in the owner's zone. */
    fun addPause(draftId: String, title: String, start: String, end: String) {}
    fun deletePause(id: String) {}
    fun notifyWhenFree(personId: String) {}
    fun cancelFreeAlert(personId: String) {}
    fun createGroupPlanPoll(id: String, group: String, title: String, options: List<java.time.Instant>, duration: Int) {}
    fun voteGroupPlanPoll(id: String, option: Int, available: Boolean) {}
    fun deleteGroupPlanPoll(id: String) {}
    fun proposePlan(draftId: String, personId: String, title: String, location: String, start: java.time.Instant, end: java.time.Instant) {}
    fun proposePlanTime(draftId: String, id: String, start: java.time.Instant, end: java.time.Instant) {}
    fun answerPlanTime(id: String, accept: Boolean, start: String, end: String) {}
    fun answerPlan(id: String, accept: Boolean) {}
    fun cancelPlan(id: String) {}
    /** Saves the phone's current location as a place that shares [label] on arrival. */
    fun addAutoPlace(label: String) = addAutoPlace(label, com.example.findme.places.AutoPlaces.RADIUS, null,
        com.example.findme.places.AutoPlaces.suggestedCategory(label))
    /**
     * Saves [at] (an address found with [searchAddress]), or the current location when null, as a zone of
     * [radius] metres that holds your activities of [category] (null for none).
     */
    fun addAutoPlace(label: String, radius: Float, at: com.example.findme.places.AutoPlaces.Found?, category: String?) {}
    suspend fun searchAddress(query: String): List<com.example.findme.places.AutoPlaces.Found> = emptyList()
    /** Keeps your attendance to university and work activities, counting from today the first time. */
    fun setAttendance(enabled: Boolean) {}
    fun refreshAttendance() {}
    /** Marks one date by hand: attended, missed, or null to go back to how Near counts it by itself. */
    fun markAttendance(scheduleId: String, date: String, present: Boolean?) {}
    /** Shares «En la calle» as your place outside every saved place, next to your activity. */
    fun setStreetStatus(enabled: Boolean) {}
    fun removeAutoPlace(id: String) {}
    fun refreshAutoPlaces() {}
    /** Creates the group when [id] is null, or renames it; its members become exactly [members]. */
    fun saveGroup(draftId: String, id: String?, name: String, members: Set<String>) {}
    fun deleteGroup(id: String) {}
    fun sendToGroup(groupId: String, message: QuickMessage) {}
    fun saveQuickStatus(status: com.example.findme.data.local.QuickStatus) {}
    fun deleteQuickStatus(text: String) {}
    fun setStatus(text: String, minutes: Long) {}
    fun clearStatus() {}
    fun invite() {}
    fun accept(code: String) {}
    fun disconnect(id: String) {}
    suspend fun sharedSchedulesForAvailability(contactId: String): SharedSchedules? = null
    fun requestScheduleFollow(leaderId: String) {}
    fun approveScheduleFollow(id: String) {}
    fun endScheduleFollow(id: String, keepAll: Boolean?) {}
    /** Saves the activities chosen in the sheet, only when the person applies them. */
    fun applyFollowedActivities(requestId: String, add: Set<String>, remove: Set<String>) {}
    fun selectPerson(profile: AccountProfile) {}
    fun saveMessage(label: String, message: String) {}
    fun deleteMessage(id: String) {}
    fun send(message: QuickMessage) {}
    fun saveConnectionPreference(preference: ConnectionPreference) {}
    fun markSignalRead(id: String) {}
    fun deleteSignal(id: String) {}
    fun changePassword(current: String, new: String, confirmation: String) {}
    fun deleteAccount(password: String) {}
    /** JSON copy of the signed-in account's data, or null when nothing is loaded. */
    fun exportData(): String? = null
    fun exportFinished(saved: Boolean) {}
}
