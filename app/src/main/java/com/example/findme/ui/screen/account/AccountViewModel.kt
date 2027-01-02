package com.example.findme.ui.screen.account

import android.app.Application
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.findme.data.model.*
import com.example.findme.data.repository.AccountRepository
import com.example.findme.data.network.accountId
import com.example.findme.domain.model.validateSchedule
import com.example.findme.domain.model.conflictMessage
import com.example.findme.domain.model.findScheduleConflict
import com.example.findme.domain.model.withPauses
import com.example.findme.domain.model.occurrencesOn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.example.findme.data.local.*
import com.example.findme.data.repository.AccountLiveUpdates
import com.example.findme.data.repository.StatusRepository
import com.example.findme.domain.model.UserCurrentStatus
import com.example.findme.domain.model.ScheduleSyncGuard
import com.example.findme.domain.model.ConnectionControls
import com.example.findme.util.NotificationHelper
import com.example.findme.push.PushAlerts
import com.example.findme.places.AutoPlaces
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

data class AccountState(
    val settings: AccountSettings = AccountSettings(),
    val lastSync: Instant? = null,
    val deleting: Map<String, String> = emptyMap(),
    val alarmTestMessage: String? = null,
    val syncIssue: Boolean = false,
    val peopleRevision: Int = 0,
    val scheduleRevision: Int = 0,
    val scheduleDate: java.time.LocalDate? = null,
    val initializing: Boolean = true,
    val signedIn: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val confirmationEmail: String? = null,
    /** Signed in through a recovery link; the new password has not been chosen yet. */
    val passwordRecovery: Boolean = false,
    /** Address and [android.os.SystemClock.elapsedRealtime] of the last recovery email sent. */
    val recoveryEmailSent: SentEmail? = null,
    /** [android.os.SystemClock.elapsedRealtime] of the last confirmation email sent. */
    val confirmationSentAt: Long? = null,
    val loginRevision: Int = 0,
    val profile: AccountProfile? = null,
    val schedules: List<ScheduleDto> = emptyList(),
    val savedScheduleDraftId: String? = null,
    val scheduleDrafts: List<ScheduleDraft> = emptyList(),
    val protectedTime: List<ProtectedTime> = emptyList(),
    val statuses: List<StatusOverrideDto> = emptyList(),
    val connections: List<PersonConnection> = emptyList(),
    val profiles: List<AccountProfile> = emptyList(),
    val selectedPerson: AccountProfile? = null,
    val scheduleFollowRequests: List<com.example.findme.data.model.ScheduleFollowRequest>? = null,
    val personSchedules: List<ScheduleDto> = emptyList(),
    val incomingVisibility: Map<String, ConnectionVisibility> = emptyMap(),
    val peopleSchedulesFresh: Boolean = false,
    val peopleStatusesFresh: Boolean = false,
    val personStatuses: List<StatusOverrideDto> = emptyList(),
    val messages: List<QuickMessage> = emptyList(),
    val signals: List<ConnectionSignal> = emptyList(),
    val invitation: ConnectionInvitation? = null,
    val preferences: List<ConnectionPreference> = emptyList(),
    /** Own pauses and those of people who share their schedule. Already applied to the schedules above. */
    val pauses: List<SchedulePause> = emptyList(),
    /** People this account asked to be told about when they are free. */
    /** Your own attendance marks, loaded while attendance is on. */
    val attendance: List<ActivityAttendance> = emptyList(),
    val freeAlerts: List<FreeAlert> = emptyList(),
    /** Plans sent or received by this account. */
    val plans: List<PlanProposal> = emptyList(),
    val groupPlanPolls: List<GroupPlanPoll> = emptyList(),
    /** Places saved on this phone for the automatic status; they are never sent anywhere. */
    val autoPlaces: List<com.example.findme.places.AutoPlace> = emptyList(),
    /** Private groups of this account and who is in each. */
    val groups: List<PersonGroup> = emptyList(),
    val groupMembers: List<PersonGroupMember> = emptyList(),
    /** Schedules and statuses of every connected person (not only [selectedPerson]), for the group view. */
    val othersSchedules: List<ScheduleDto> = emptyList(),
    val othersStatuses: List<StatusOverrideDto> = emptyList()
) {
    fun membersOf(groupId: String): List<String> = groupMembers.filter { it.groupId == groupId }.map { it.memberId }
    /** Nicknames, sharing choices and silenced people, as decided by the signed-in person. */
    val controls: ConnectionControls get() = ConnectionControls(profile?.id.orEmpty(), connections, preferences)
}

data class SentEmail(val address: String, val at: Long)

/** Wait before offering to send the same kind of email again; the server also limits how often it sends. */
const val EMAIL_RESEND_SECONDS = 60

private const val SAVE_FAILED = "No se pudieron guardar los datos. Inténtalo de nuevo."
private const val LOAD_FAILED = "No se pudieron cargar tus datos. Inténtalo de nuevo en unos minutos."

class AccountViewModel internal constructor(
    application: Application,
    private val repository: AccountRepository,
) : AndroidViewModel(application), AccountActions {
    constructor(application: Application) : this(application, AccountRepository())
    private val preferences = AccountSettingsRepository(application)
    private val snapshotMutex = Mutex()
    private val scheduleSync = ScheduleSyncGuard()
    private var baselineOwner: String? = null
    /** The account whose data was loaded after signing in; a token refresh of the same account loads nothing again. */
    private var loadedOwner: String? = null
    private val messageNotifications = com.example.findme.domain.model.MessageNotificationTracker()
    private var knownStatuses = mutableMapOf<String, String>()
    private var allSchedules: List<ScheduleDto> = emptyList()
    private var allStatuses: List<StatusOverrideDto> = emptyList()
    private val cacheWrites = com.example.findme.data.local.SkipUnchanged<AccountSnapshot>()
    private val widgetWrites = com.example.findme.data.local.SkipUnchanged<Triple<List<AccountProfile>, List<ScheduleDto>, List<StatusOverrideDto>>>()
    private val _state = MutableStateFlow(AccountState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repository.auth.sessionStatus.collect { status ->
                // Initializing has no user yet; wait until the SDK finishes restoring its session.
                if (status is io.github.jan.supabase.auth.status.SessionStatus.Initializing) return@collect
                val id = repository.auth.accountId()
                if (id == null) {
                    loadedOwner = null
                    PendingPasswordRecovery.clear(getApplication())
                    launch { runCatching { com.example.findme.places.AutoPlaces.register(getApplication(), null) } }
                    // Keep the resend countdowns: signing out does not let the server send sooner.
                    _state.value = AccountState(initializing = false,
                        recoveryEmailSent = _state.value.recoveryEmailSent, confirmationSentAt = _state.value.confirmationSentAt)
                    com.example.findme.widget.WidgetStore.clear(getApplication())
                    AccountCache.clear(getApplication())
                    forgetWrites()
                }
                else if (status is io.github.jan.supabase.auth.status.SessionStatus.RefreshFailure) {
                    // Still signed in: the token could not be renewed yet (no network after waking up, a server
                    // hiccup) and the SDK keeps retrying. Show the last sync meanwhile instead of the login screen.
                    val recovering = PendingPasswordRecovery.isPending(getApplication(), id)
                    _state.update { old -> old.copy(initializing = false, signedIn = true, syncIssue = true,
                        passwordRecovery = old.passwordRecovery || recovering) }
                    if (_state.value.profile?.id != id) restoreCache(id)
                }
                else if (loadedOwner != id) {
                    loadedOwner = id
                    // A recovery link that was opened but never finished still demands the new password.
                    val recovering = PendingPasswordRecovery.isPending(getApplication(), id)
                    _state.update { old -> old.copy(initializing = false, signedIn = true,
                        passwordRecovery = old.passwordRecovery || recovering) }
                    // This device receives this account's pushes from now on.
                    launch { com.example.findme.push.PushTokens.register() }
                    launch { activateAutoPlaces(id) }
                    // Show the last successful sync at once, then refresh it from the network.
                    restoreCache(id)
                    ScheduleDraftStore.observe(getApplication(), id).first().filter { it.sync == DraftSync.Pending }
                        .forEach { ScheduleEditWorker.enqueue(getApplication(), id, it.id) }
                    refresh()
                }
                // The token was renewed after failing: catch up with what changed meanwhile.
                else if (_state.value.syncIssue) refresh()
            }
        }
    }

    init {
        viewModelScope.launch {
            repository.auth.sessionStatus.collectLatest {
                val id = repository.auth.accountId() ?: return@collectLatest
                preferences.settings(id).combine(ScheduleDraftStore.observe(getApplication(), id), ::Pair)
                    .collect { (settings, drafts) ->
                        if (repository.auth.accountId() == id) {
                            val before = _state.value.scheduleDrafts
                            _state.update { it.copy(settings = settings, scheduleDrafts = drafts) }
                            if (drafts.any { next -> next.sync == DraftSync.Synced &&
                                    before.any { it.id == next.id && it.sync == DraftSync.Pending } }) {
                                // A worker updated the remote schedule while the editor was away.
                                _state.first { !it.busy }
                                refresh()
                            }
                        }
                    }
            }
        }
    }

    init {
        viewModelScope.launch {
            repository.auth.sessionStatus.map { repository.auth.accountId() }.distinctUntilChanged()
                .collectLatest { owner ->
                    _state.update { it.copy(autoPlaces = emptyList()) }
                    if (owner == null) return@collectLatest
                    AutoPlaces.observe(getApplication(), owner)
                        .catch { android.util.Log.w("AccountViewModel", "Could not read saved places", it) }
                        .collect { places -> _state.update { it.copy(autoPlaces = places) } }
                }
        }
    }

    /** [failure] is shown for unexpected server errors; reads must not claim that something failed to save. */
    private fun perform(quiet: Boolean = false, failure: String = SAVE_FAILED, action: suspend () -> Unit) {
        // What the person asked for waits for a refresh in progress instead of being dropped; only one
        // action waits at a time, so a second tap does not pile up behind the first.
        val waitsForRefresh = _state.value.busy && refreshing && !quiet && !actionWaiting
        if (_state.value.busy && !waitsForRefresh) {
            // Say why nothing happened instead of dropping the tap silently. A refresh is simply skipped.
            if (!quiet) _state.update { it.copy(notice = "Espera a que termine la operación en curso e inténtalo de nuevo.") }
            return
        }
        if (waitsForRefresh) actionWaiting = true
        else {
            refreshing = quiet
            _state.update { it.copy(busy = true, error = null, notice = null, savedScheduleDraftId = null) }
        }
        viewModelScope.launch {
            if (waitsForRefresh) {
                try { operations.lock() } catch (cancelled: CancellationException) { actionWaiting = false; throw cancelled }
                actionWaiting = false
                refreshing = false
                _state.update { it.copy(busy = true, error = null, notice = null, savedScheduleDraftId = null) }
            } else {
                operations.lock()
                _state.update { it.copy(busy = true) }
            }
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: IllegalArgumentException) {
                // A bare require() carries Kotlin's own English text, which says nothing to the person.
                _state.update { it.copy(error = error.message?.takeUnless { it == "Failed requirement." } ?: "Revisa los datos ingresados.") }
            }
            catch (error: io.github.jan.supabase.postgrest.exception.PostgrestRestException) {
                val message = when (error.code) {
                    // The same code comes from every unique rule; only the username one is about the username.
                    "23505" -> if (error.message.orEmpty().contains("username", ignoreCase = true)) "Ese nombre de usuario ya está ocupado. Elige otro."
                        else "Ese dato ya existe. Actualiza la pantalla e inténtalo de nuevo."
                    "23P01" -> "Este horario coincide con otra actividad. Actualiza tu horario y elige otra hora."
                    "FM001" -> "Llegaste al máximo permitido. Elimina elementos que ya no uses e inténtalo de nuevo."
                    "FM002" -> "Demasiados intentos seguidos. Espera unos minutos e inténtalo de nuevo."
                    "FM004" -> "La fecha o las horas de esta actividad no son válidas. Revisa la ocurrencia."
                    "FM003" -> "La zona horaria del teléfono no es válida. Revisa la configuración de fecha y hora."
                    "FM005" -> "Ese horario ya no está libre para quien te propuso el plan. Pídele que proponga otro."
                    "FM006" -> "El contacto dejó de compartir su horario. La sincronización sigue activa. Puedes cerrarla sin guardar una copia."
                    "FM007" -> "La conexión terminó. Ya no se puede aceptar el plan."
                    "FM008" -> "No pudimos identificar con seguridad las actividades de este plan antiguo. Revisa ambos horarios antes de quitarlo."
                    else -> failure
                }
                // Only the code: the full error carries the request URL with account ids.
                if (message == failure) android.util.Log.w("AccountViewModel", "Server rejected the request (code ${error.code})")
                _state.update { it.copy(error = message) }
            }
            catch (error: Exception) {
                android.util.Log.w("AccountViewModel", "Account operation failed", error)
                _state.update { it.copy(error = "No se pudo completar la operación. Comprueba tu conexión, tus datos y la configuración de cuentas del servidor.") }
            } finally {
                refreshing = false
                _state.update { it.copy(busy = false, initializing = false) }
                operations.unlock()
            }
        }
    }

    /** One account operation at a time; an action the person asked for during a refresh waits here for it. */
    private val operations = kotlinx.coroutines.sync.Mutex()
    private var refreshing = false
    private var actionWaiting = false

    /**
     * A deletion still inside its undo window is confirmed when the screen goes away: the timer that
     * would have done it dies with this ViewModel, and the activity would silently stay.
     */
    override fun onCleared() {
        val current = _state.value
        val owner = current.profile?.id
        val pending = current.deleting.keys.mapNotNull { id -> current.schedules.find { it.id == id } }
        if (owner != null && pending.isNotEmpty()) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
                for (row in pending) {
                    try {
                        if (repository.userId() != owner) break
                        if (row.sourceId != null) repository.deleteFollowedActivity(row.id) else repository.deleteSchedule(row.id)
                    } catch (error: Exception) {
                        android.util.Log.w("AccountViewModel", "Pending deletion not confirmed (${error.javaClass.simpleName})")
                    }
                }
            }
        }
        super.onCleared()
    }

    override fun requestPasswordReset(email: String) = perform {
        require(com.example.findme.domain.model.Registration.isEmail(email)) { "Introduce un correo válido." }
        repository.requestPasswordReset(email)
        _state.update { it.copy(recoveryEmailSent = SentEmail(email.trim(), android.os.SystemClock.elapsedRealtime()),
            notice = "Si ese correo tiene una cuenta, recibirás un enlace para elegir otra contraseña. " +
            "Ábrelo en este teléfono y revisa también la carpeta de spam.") }
    }
    /** Called when the recovery email's link opens the app. */
    fun completePasswordRecovery(code: String) = perform(failure = LOAD_FAILED) {
        // Set before the session appears, so the app never shows the account behind the new-password page.
        _state.update { it.copy(passwordRecovery = true) }
        try { repository.exchangeRecoveryCode(code) }
        catch (error: Exception) {
            _state.update { it.copy(passwordRecovery = PendingPasswordRecovery.isPending(getApplication(), repository.auth.currentUserOrNull()?.id.orEmpty())) }
            throw error
        }
        PendingPasswordRecovery.mark(getApplication(), repository.userId())
        _state.update { it.copy(signedIn = true, passwordRecovery = true, recoveryEmailSent = null) }
        // The session listener's refresh is skipped while this action is running, so load here.
        load()
    }
    fun recoveryLinkFailed() {
        _state.update { it.copy(error = "El enlace para cambiar la contraseña no es válido o venció. Solicita uno nuevo.") }
    }
    override fun setRecoveredPassword(password: String, confirmation: String) = perform {
        require(password == confirmation) { "Las contraseñas no coinciden." }
        repository.setPassword(password)
        PendingPasswordRecovery.clear(getApplication())
        _state.update { it.copy(passwordRecovery = false, notice = "Contraseña actualizada. Ya puedes usarla para entrar.") }
    }
    /** Leaving without a new password signs out: the link's session must not stand in for the password. */
    override fun cancelPasswordRecovery() = logout()
    override fun login(username: String, password: String) = perform(failure = LOAD_FAILED) {
        require(com.example.findme.domain.model.Username.isValid(username) && password.isNotBlank()) { "Introduce un usuario válido y tu contraseña." }
        repository.signIn(username, password)
        if (repository.auth.currentUserOrNull() == null) {
            _state.update { it.copy(notice = "Revisa tu correo para confirmar la cuenta y después inicia sesión.") }
        } else load()
    }

    private suspend fun <T> readSection(section: String, read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        val code = (error as? io.github.jan.supabase.postgrest.exception.PostgrestRestException)?.code
            ?: error.javaClass.simpleName
        android.util.Log.w("AccountViewModel", "Unable to synchronize $section ($code)")
        null
    }

    /** Zone the server last refused, so an unknown device zone is not sent again on every refresh. */
    private var refusedTimezone: String? = null

    /**
     * The profile's zone was fixed when the account was created, so a wrong phone setting or a trip
     * left schedules, reminders and pushes shifted. Keep it equal to the phone's zone.
     */
    private suspend fun followPhoneTimezone(profile: AccountProfile): AccountProfile {
        val zone = ZoneId.systemDefault().id
        if (profile.timezone == zone || zone == refusedTimezone) return profile
        return try { repository.updateTimezone(zone) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: io.github.jan.supabase.postgrest.exception.PostgrestRestException) {
            // The server rejects zones it does not know (FM003); a network failure is retried next refresh.
            android.util.Log.w("AccountViewModel", "Time zone not accepted (code ${error.code})")
            refusedTimezone = zone
            profile
        } catch (error: Exception) {
            android.util.Log.w("AccountViewModel", "Unable to synchronize time zone (${error.javaClass.simpleName})")
            profile
        }
    }

    private suspend fun load() = snapshotMutex.withLock {
        coroutineScope {
            val id = repository.userId()
            val scheduleRevision = scheduleSync.snapshotRevision()
            val profileRequest = async { readSection("profile", repository::ensureProfile) }
            val connectionsRequest = async { readSection("connections", repository::connections) }
            val profilesRequest = async { readSection("people", repository::profiles) }
            val messagesRequest = async { readSection("quick messages", repository::quickMessages) }
            val signalsRequest = async { readSection("inbox", repository::receivedSignals) }
            val schedulesRequest = async { readSection("schedules", repository::accessibleSchedules) }
            val followsRequest = async { readSection("schedule follows", repository::scheduleFollowRequests) }
            val statusesRequest = async { readSection("statuses", repository::accessibleStatuses) }
            val visibilityRequest = async { readSection("incoming visibility", repository::incomingConnectionVisibility) }
            val preferencesRequest = async { readSection("connection preferences", repository::connectionPreferences) }
            // Not part of a complete sync: a server without the pauses table still syncs everything else.
            val pausesRequest = async { readSection("schedule pauses", repository::pauses) }
            val freeAlertsRequest = async { readSection("free alerts", repository::freeAlerts) }
            val plansRequest = async { readSection("plans", repository::plans) }
            val protectedTimeRequest = async { readSection("protected time", repository::protectedTime) }
            val groupsRequest = async { readSection("groups", repository::groups) }
            val groupPlanPollsRequest = async { readSection("group plan polls", repository::groupPlanPolls) }
            val groupMembersRequest = async { readSection("group members", repository::groupMembers) }
            val remoteProfile = profileRequest.await()
            val remoteConnections = connectionsRequest.await()
            val remoteProfiles = profilesRequest.await()
            val remoteMessages = messagesRequest.await()
            val remoteSignals = signalsRequest.await()
            val remoteSchedules = schedulesRequest.await()
            val remoteFollows = followsRequest.await()
            val remoteStatuses = statusesRequest.await()
            val remotePreferences = preferencesRequest.await()
            val remoteVisibility = visibilityRequest.await()
            val remotePauses = pausesRequest.await()
            val remoteFreeAlerts = freeAlertsRequest.await()
            val remotePlans = plansRequest.await()
            val remoteProtectedTime = protectedTimeRequest.await()
            val remoteGroups = groupsRequest.await()
            val remoteGroupPlanPolls = groupPlanPollsRequest.await()
            val remoteGroupMembers = groupMembersRequest.await()
            if (repository.auth.currentUserOrNull()?.id != id) return@coroutineScope

            val old = _state.value
            val previous = if (old.profile?.id == id) old else null
            val loadedProfile = remoteProfile ?: previous?.profile ?: run {
                _state.update { it.copy(syncIssue = true) }
                return@coroutineScope
            }
            val profile = if (remoteProfile != null) followPhoneTimezone(remoteProfile) else loadedProfile
            val connections = remoteConnections ?: previous?.connections.orEmpty()
            val peopleIds = connections.map { it.otherPerson(id) }.toSet()
            val profiles = (remoteProfiles ?: previous?.profiles.orEmpty()).filter { it.id in peopleIds } + profile
            val visibleIds = profiles.mapTo(mutableSetOf()) { it.id }
            val messages = remoteMessages ?: previous?.messages.orEmpty()
            val signals = remoteSignals ?: previous?.signals.orEmpty()
            val preferences = (remotePreferences ?: previous?.preferences.orEmpty())
                .filter { preference -> connections.any { it.id == preference.connectionId } }
            val complete = listOf(remoteProfile, remoteConnections, remoteProfiles, remoteMessages,
                remoteSignals, remoteSchedules, remoteStatuses, remotePreferences).all { it != null }
            val previousSchedules = if (previous == null) emptyList() else allSchedules
            val previousStatuses = if (previous == null) emptyList() else allStatuses
            // An older response must not undo a confirmed save or resurrect a deleted row.
            val pauses = (remotePauses ?: previous?.pauses.orEmpty()).filter { it.userId in visibleIds }
            val ownSchedules = (if (remoteSchedules != null && scheduleSync.canApplySnapshot(scheduleRevision)) {
                remoteSchedules.filter { it.userId == id }
            } else previous?.schedules.orEmpty()).withPauses(pauses)
            val schedules = (remoteSchedules ?: previousSchedules)
                .filter { it.userId != id && it.userId in visibleIds }.withPauses(pauses) + ownSchedules
            val statuses = (remoteStatuses ?: previousStatuses).filter { it.userId in visibleIds }
            if (baselineOwner != id) {
                baselineOwner = id
                knownStatuses.clear()
            }
            val selected = previous?.selectedPerson?.let { person -> profiles.find { it.id == person.id && it.id != id } }
                ?: profiles.firstOrNull { it.id != id }
            val syncedAt = if (complete) Instant.now() else previous?.lastSync
            allSchedules = schedules
            allStatuses = statuses
            _state.update { it.copy(signedIn = true, profile = profile,
                schedules = ownSchedules, statuses = statuses.filter { it.userId == id },
                connections = connections, profiles = profiles, messages = messages, signals = signals,
                preferences = preferences, pauses = pauses, selectedPerson = selected,
                scheduleFollowRequests = remoteFollows,
                freeAlerts = (remoteFreeAlerts ?: previous?.freeAlerts.orEmpty()).filter { it.targetId in peopleIds },
                plans = (remotePlans ?: previous?.plans.orEmpty()).filter { it.senderId in peopleIds || it.recipientId in peopleIds },
                protectedTime = remoteProtectedTime ?: previous?.protectedTime.orEmpty(),
                groups = remoteGroups ?: previous?.groups.orEmpty(),
                groupPlanPolls = (remoteGroupPlanPolls ?: previous?.groupPlanPolls.orEmpty())
                    .filter { poll -> poll.ownerId == id || poll.ownerId in peopleIds },
                groupMembers = (remoteGroupMembers ?: previous?.groupMembers.orEmpty()).filter { it.memberId in peopleIds },
                othersSchedules = schedules.filter { it.userId != id }, othersStatuses = statuses.filter { it.userId != id }, personSchedules = schedules.filter { it.userId == selected?.id },
                personStatuses = statuses.filter { it.userId == selected?.id }, lastSync = syncedAt, syncIssue = !complete,
                incomingVisibility = remoteVisibility.orEmpty().filter { it.personId in peopleIds }.associateBy { it.personId },
                peopleSchedulesFresh = remoteSchedules != null, peopleStatusesFresh = remoteStatuses != null) }
            val current = _state.value
            if (remoteSignals != null && remotePreferences != null && remoteProfiles != null && remoteConnections != null) {
                val newSignals = messageNotifications.update(id, signals, current.settings.messages)
                current.controls.notifiable(newSignals).filterNot { current.settings.options.silenced(it.senderId) }.forEach { signal ->
                    val sender = profiles.find { it.id == signal.senderId }?.let(current.controls::nameOf) ?: "Tu gente"
                    NotificationHelper.showMessageNotification(getApplication(), signal.id, sender, signal.message,
                        NotificationHelper.Reply(id, signal.senderId, messages.map { it.message }.filter { it.trim().length in 1..240 }.distinct().take(5)))
                }
            }
            // A reload that brought nothing new rewrites neither the cache nor the widget (and what hangs off it:
            // reminders, attendance), unless the last write is old enough for its sync time to matter.
            if (complete || previous != null) saveCurrentCache(onlyIfChanged = true)
            if (remoteSchedules != null && remotePauses != null && remoteStatuses != null &&
                remoteConnections != null && remoteProfiles != null) {
                publishWidgetSnapshot(remoteSync = true)
            }
            if (remoteSchedules != null && remoteStatuses != null && remotePreferences != null) updateStatusNotifications()
        }
    }

    private suspend fun refreshAfterSave(notice: String? = null) {
        val owner = repository.auth.currentUserOrNull()?.id ?: return
        if (notice != null) _state.update { it.copy(notice = notice) }
        if (readSection("after saving") { load() } == null && repository.auth.currentUserOrNull()?.id == owner) {
            _state.update { it.copy(syncIssue = true) }
        }
    }

    private suspend fun saveCurrentCache(onlyIfChanged: Boolean = false) {
        val current = _state.value
        val profile = current.profile ?: return
        val snapshot = AccountSnapshot(profile.id, profile, current.profiles, allSchedules, allStatuses,
            current.connections, current.messages, current.signals, current.lastSync?.toString().orEmpty(),
            current.preferences, current.pauses)
        val content = snapshot.copy(syncedAt = "")
        if (onlyIfChanged && cacheWrites.unchanged(content)) return
        saveCache(snapshot)
        cacheWrites.wrote(content)
    }

    /** The stored copies were removed, so the next reload must write them even with the same data. */
    private fun forgetWrites() { cacheWrites.reset(); widgetWrites.reset() }

    private suspend fun saveCache(snapshot: AccountSnapshot) {
        try {
            if (repository.auth.currentUserOrNull()?.id == snapshot.owner) AccountCache.save(getApplication(), snapshot)
            // A logout that happened during the write must not leave this account's data behind.
            if (repository.auth.currentUserOrNull()?.id != snapshot.owner) AccountCache.clear(getApplication())
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { android.util.Log.w("AccountViewModel", "Account cache update failed", error) }
    }

    private suspend fun restoreCache(id: String) {
        val cached = try { AccountCache.load(getApplication(), id) } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null } ?: return
        if (repository.auth.accountId() != id || _state.value.profile != null) return
        val cutoff = Instant.now().minusSeconds(86400)
        val signals = cached.signals.filter { runCatching { Instant.parse(it.createdAt) > cutoff }.getOrDefault(false) }
        // Messages already seen before closing the app are not notified again.
        messageNotifications.update(id, signals, enabled = false)
        val selected = cached.profiles.firstOrNull { it.id != id }
        allSchedules = cached.schedules
        allStatuses = cached.statuses
        _state.update { it.copy(signedIn = true, initializing = false, profile = cached.profile,
            schedules = cached.schedules.filter { row -> row.userId == id }, statuses = cached.statuses.filter { row -> row.userId == id },
            connections = cached.connections, profiles = cached.profiles, messages = cached.messages, signals = signals,
            preferences = cached.preferences, pauses = cached.pauses,
            selectedPerson = selected, personSchedules = cached.schedules.filter { row -> row.userId == selected?.id },
            personStatuses = cached.statuses.filter { row -> row.userId == selected?.id },
            othersSchedules = cached.schedules.filter { row -> row.userId != id }, othersStatuses = cached.statuses.filter { row -> row.userId != id },
            lastSync = runCatching { Instant.parse(cached.syncedAt) }.getOrNull()) }
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    suspend fun observeWhileVisible(): Unit = coroutineScope {
        launch {
            while (isActive) {
                // On opening, then every few minutes: geofences report entering and leaving in between, so
                // this only catches a transition they missed, and does not keep the location radios busy.
                runCatching { com.example.findme.places.AutoPlaces.reconcile(getApplication(), locate = true) }
                delay(com.example.findme.places.AutoPlaces.VISIBLE_CHECK_MS)
            }
        }
        launch {
            while (isActive) {
                delay(15_000)
                val cutoff = Instant.now().minusSeconds(86400)
                _state.update { old -> old.copy(signals = old.signals.filter {
                    runCatching { Instant.parse(it.createdAt) > cutoff }.getOrDefault(false)
                }) }
                updateStatusNotifications()
            }
        }
        repository.auth.sessionStatus.collectLatest {
            val id = repository.auth.currentUserOrNull()?.id ?: return@collectLatest
            AccountLiveUpdates.observe(id).sample(500).collect {
                try { load() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { _state.update { old -> old.copy(syncIssue = true) } }
            }
        }
    }

    private suspend fun publishWidgetSnapshot(remoteSync: Boolean = false) {
        val profile = _state.value.profile ?: return
        if (repository.auth.currentUserOrNull()?.id != profile.id) return
        val profiles = _state.value.profiles.filterNot { it.id == profile.id } + profile
        val content = Triple(profiles, allSchedules, allStatuses)
        if (remoteSync && widgetWrites.unchanged(content)) return
        try {
            com.example.findme.widget.WidgetStore.publish(getApplication(), profile.id, profiles, allSchedules, allStatuses, remoteSync = remoteSync) {
                repository.auth.currentUserOrNull()?.id == profile.id
            }
            if (remoteSync) widgetWrites.wrote(content)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { android.util.Log.w("AccountViewModel", "Widget update failed", error) }
    }

    private fun updateStatusNotifications() {
        val state = _state.value
        val own = state.profile?.id ?: return
        if (repository.auth.currentUserOrNull()?.id != own) return
        val activeIds = state.profiles.map { it.id }.toSet()
        knownStatuses.keys.retainAll(activeIds)
        val controls = state.controls
        state.profiles.filter { it.id != own }.forEach { person ->
            val zone = runCatching { ZoneId.of(person.timezone) }.getOrDefault(ZoneId.systemDefault())
            val now = ZonedDateTime.now(zone)
            val status = StatusRepository.calculateStatus(person.displayName,
                allSchedules.filter { it.userId == person.id }, allStatuses.filter { it.userId == person.id },
                now.dayOfWeek.value, now)
            val key = when (status) {
                is UserCurrentStatus.InClass -> "activity:${status.currentSchedule.id}"
                is UserCurrentStatus.Override -> "status:${status.customLocation}:${status.customMessage}"
                else -> "schedule"
            }
            val previous = knownStatuses.put(person.id, key)
            // A silenced person's changes are still tracked, so unsilencing does not replay them.
            if (previous != null && previous != key && !controls.isMuted(person.id) && !state.settings.options.silenced(person.id)) {
                val name = controls.nameOf(person)
                when {
                    status is UserCurrentStatus.Override && state.settings.statuses ->
                        NotificationHelper.showStatusNotification(getApplication(), person.id, name,
                            PushAlerts.statusText(status.customLocation, status.customMessage), owner = own)
                    status is UserCurrentStatus.InClass && state.settings.activities ->
                        NotificationHelper.showStatusNotification(getApplication(), person.id, name,
                            PushAlerts.activityText(status.currentSchedule.title, status.currentSchedule.location), activity = true, owner = own)
                    previous.startsWith("status:") && state.settings.statuses ->
                        NotificationHelper.showStatusNotification(getApplication(), person.id, name, PushAlerts.STATUS_ENDED, owner = own)
                }
            }
        }
    }

    fun openPeople() { _state.update { it.copy(peopleRevision = it.peopleRevision + 1) } }
    fun openSchedule(day: java.time.LocalDate? = null) {
        _state.update { it.copy(scheduleRevision = it.scheduleRevision + 1, scheduleDate = day) }
    }
    override fun setAlert(alert: AccountAlert, enabled: Boolean) {
        val id = repository.auth.currentUserOrNull()?.id ?: return
        viewModelScope.launch { preferences.setAlert(id, alert, enabled) }
    }
    override fun setTheme(theme: AppTheme) { viewModelScope.launch { preferences.setTheme(theme) } }
    override fun updateOptions(edit: (com.example.findme.data.local.PersonalOptions) -> com.example.findme.data.local.PersonalOptions) {
        val owner = repository.auth.currentUserOrNull()?.id ?: return
        viewModelScope.launch {
            preferences.updateOptions(owner, edit)
            com.example.findme.reminders.ActivityReminders.reschedule(getApplication())
            com.example.findme.reminders.LateReminder.schedule(getApplication())
            com.example.findme.widget.NearWidgets.updateAll(getApplication())
        }
    }

    override fun setReminders(enabled: Boolean) {
        val id = repository.auth.currentUserOrNull()?.id ?: return
        viewModelScope.launch {
            preferences.setReminders(id, enabled)
            com.example.findme.reminders.ActivityReminders.reschedule(getApplication())
            runCatching { com.example.findme.reminders.LateReminder.schedule(getApplication()) }
            com.example.findme.widget.NearWidgets.updateAll(getApplication())
        }
    }
    override fun setKindReminder(kind: ReminderKind, reminder: KindReminder) {
        val id = repository.auth.currentUserOrNull()?.id ?: return
        viewModelScope.launch {
            preferences.setKindReminder(id, kind, reminder)
            // An alarm is scheduled as a visible alarm clock, a notification as a plain exact alarm.
            com.example.findme.reminders.ActivityReminders.reschedule(getApplication())
            runCatching { com.example.findme.reminders.LateReminder.schedule(getApplication()) }
            com.example.findme.widget.NearWidgets.updateAll(getApplication())
            if (!preferences.settings(id).first().anyAlarm) com.example.findme.reminders.ReminderAlarm.cancel(getApplication())
        }
    }
    override fun setAlarmSound(uri: String?) {
        val id = repository.auth.currentUserOrNull()?.id ?: return
        viewModelScope.launch { preferences.setAlarmSound(id, uri) }
    }
    override fun setAlarmVibrate(enabled: Boolean) {
        val id = repository.auth.currentUserOrNull()?.id ?: return
        viewModelScope.launch { preferences.setAlarmVibrate(id, enabled) }
    }
    override fun setAlarmSnoozeMinutes(minutes: Int) {
        val id = repository.auth.currentUserOrNull()?.id ?: return
        viewModelScope.launch { preferences.setAlarmSnoozeMinutes(id, minutes) }
    }
    override fun scheduleAlarmTest() {
        val owner = repository.auth.currentUserOrNull()?.id ?: return
        val app = getApplication<android.app.Application>()
        val message = try {
            if (com.example.findme.reminders.ActivityReminders.scheduleTest(app, owner))
                "Prueba programada para dentro de un minuto. Ya puedes bloquear el teléfono."
            else "Prueba programada. Android puede retrasarla porque las alarmas exactas están desactivadas."
        } catch (_: RuntimeException) {
            "Android no pudo programar la prueba."
        }
        _state.update { it.copy(alarmTestMessage = message) }
    }

    override fun testAlarm() {
        val app = getApplication<android.app.Application>()
        val ringing = com.example.findme.reminders.ReminderAlarm.Ringing.of("test", "Así sonará tu alarma",
            "Prueba de los recordatorios de Near", startsAt = 0L, settings = _state.value.settings)
        com.example.findme.reminders.ReminderAlarm.ring(app, ringing)
    }

    override fun refresh() = perform(quiet = true, failure = LOAD_FAILED) { load() }
    override fun register(name: String, email: String, username: String, password: String, confirmation: String) = perform {
        com.example.findme.domain.model.Registration.error(name, email, username, password, confirmation)?.let { throw IllegalArgumentException(it) }
        com.example.findme.data.repository.AuthorizedSignup.register(name, email, username, password)
        _state.update { it.copy(confirmationEmail = email.trim(), confirmationSentAt = android.os.SystemClock.elapsedRealtime()) }
    }
    override fun resendConfirmation(email: String) = perform {
        require(com.example.findme.domain.model.Registration.isEmail(email)) { "Introduce un correo válido." }
        com.example.findme.data.repository.AuthorizedSignup.resend(email)
        _state.update { it.copy(confirmationEmail = email.trim(), confirmationSentAt = android.os.SystemClock.elapsedRealtime(),
            notice = "Solicitud enviada. Revisa tu correo y la carpeta de spam.") }
    }
    override fun finishRegistration() {
        _state.update { it.copy(confirmationEmail = null, error = null, notice = null, loginRevision = it.loginRevision + 1) }
    }
    override fun saveProfile(name: String, username: String) = perform {
        val profile = repository.saveProfile(name, username)
        _state.update { old -> old.copy(profile = profile,
            profiles = old.profiles.filterNot { it.id == profile.id } + profile,
            notice = "Perfil guardado.") }
        publishWidgetSnapshot()
    }
    override fun logout() = perform {
        // While the session still exists, so the server accepts removing this device.
        com.example.findme.push.PushTokens.unregister()
        forgetAutoPlaces()
        repository.signOut()
        PendingPasswordRecovery.clear(getApplication())
        _state.value = AccountState(initializing = false,
            recoveryEmailSent = _state.value.recoveryEmailSent, confirmationSentAt = _state.value.confirmationSentAt)
        com.example.findme.widget.WidgetStore.clear(getApplication())
        forgetWrites()
    }
    override fun addProtectedTime(draftId: String, day: Int, start: String, end: String) = perform {
        require(day in 0..7 && java.time.LocalTime.parse(start) != java.time.LocalTime.parse(end)) {
            "Elige un intervalo válido."
        }
        val owner = repository.userId()
        val current = repository.protectedTime()
        if (current.none { it.dayOfWeek == day &&
                java.time.LocalTime.parse(it.startTime) == java.time.LocalTime.parse(start) &&
                java.time.LocalTime.parse(it.endTime) == java.time.LocalTime.parse(end) }) {
            repository.addProtectedTime(day, start, end)
        }
        if (repository.auth.currentUserOrNull()?.id != owner) return@perform
        val rows = repository.protectedTime()
        _state.update { it.copy(protectedTime = rows, savedScheduleDraftId = draftId, notice = "Franja protegida.") }
    }

    override fun deleteProtectedTime(id: String) = perform {
        val owner = repository.userId()
        repository.deleteProtectedTime(id)
        if (repository.auth.currentUserOrNull()?.id != owner) return@perform
        _state.update { old -> old.copy(protectedTime = old.protectedTime.filterNot { it.id == id },
            notice = "Franja eliminada.") }
    }

    override fun saveScheduleDraft(draft: ScheduleDraft) = perform(failure = "No se pudo guardar el borrador.") {
        val owner = repository.auth.accountId() ?: return@perform
        ScheduleDraftStore.save(getApplication(), owner, draft)
        if (repository.auth.accountId() == owner) {
            _state.update { it.copy(savedScheduleDraftId = draft.id, notice = "Borrador guardado en este teléfono.") }
        }
    }

    override fun discardScheduleDraft(id: String) = perform(failure = "No se pudo eliminar el borrador.") {
        val owner = repository.auth.accountId() ?: return@perform
        ScheduleDraftStore.remove(getApplication(), owner, id)
    }

    override fun saveSchedules(draftId: String, activities: List<ScheduleDto>) {
        perform {
            require(activities.isNotEmpty()) { "Elige al menos un día." }
            val currentSchedules = _state.value.schedules
            activities.forEach { activity ->
                val zone = runCatching { ZoneId.of(_state.value.profile?.timezone) }.getOrDefault(ZoneId.systemDefault())
                val error = activity.oneOffDate?.let { date ->
                    runCatching { java.time.LocalDate.parse(date) }.getOrNull()
                        ?.let { com.example.findme.domain.model.validateOneOffDate(it, java.time.LocalDate.now(zone)) }
                        ?: if (java.time.LocalDate.parse(date).dayOfWeek.value != activity.dayOfWeek) "Elige una fecha válida." else null
                } ?: validateSchedule(activity.dayOfWeek, activity.startTime, activity.endTime, activity.title, activity.endsNextDay)
                    ?: findScheduleConflict(currentSchedules, activity)?.conflictMessage()
                if (error != null) throw IllegalArgumentException(error)
            }

            val ownerId = requireNotNull(repository.auth.accountId()) { "Inicia sesión para continuar." }
            val followed = currentSchedules.singleOrNull { it.id == activities.first().id && it.sourceId != null }
            val app = getApplication<Application>()
            val connectivity = app.getSystemService(android.net.ConnectivityManager::class.java)
            val hasNetwork = connectivity?.let { manager ->
                manager.getNetworkCapabilities(manager.activeNetwork)
                    ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } == true

            suspend fun queueEdit() {
                val editedIds = activities.mapTo(mutableSetOf()) { it.id }
                val original = currentSchedules.filter { it.id in editedIds }.associateBy { it.id }
                val draft = ScheduleDraft(draftId, original.keys.singleOrNull(), activities, DraftSync.Pending, original)
                ScheduleDraftStore.save(app, ownerId, draft)
                ScheduleEditWorker.enqueue(app, ownerId, draft.id)
                _state.update { it.copy(savedScheduleDraftId = draftId, notice = "Cambio pendiente de sincronización.") }
            }
            if (followed == null && (!hasNetwork || repository.auth.currentUserOrNull()?.id != ownerId)) {
                queueEdit()
                return@perform
            }

            scheduleSync.beginWrite()
            try {
                val saved = if (followed == null) {
                    try {
                        repository.saveSchedules(activities.map { it.copy(userId = ownerId) })
                    } catch (_: java.io.IOException) {
                        queueEdit()
                        return@perform
                    }
                } else {
                    require(activities.size == 1) { "Edita una sola actividad sincronizada a la vez." }
                    val activity = activities.single()
                    require(activity.oneOffDate == followed.oneOffDate) { "Usa el cambio por fecha para reprogramar esta actividad." }
                    listOf(repository.customizeFollowedActivity(activity, requireNotNull(followed.sourceId)))
                }
                val rows = saved.withPauses(_state.value.pauses)
                if (repository.auth.currentUserOrNull()?.id != ownerId) return@perform

                val ids = rows.map { it.id }.toSet()
                allSchedules = allSchedules.filterNot { it.id in ids } + rows
                _state.update { old -> old.copy(
                    schedules = old.schedules.filterNot { it.id in ids } + rows,
                    savedScheduleDraftId = draftId,
                    notice = if (rows.size == 1) "Actividad guardada." else "Actividad guardada en ${rows.size} días."
                ) }
            } finally { scheduleSync.finishWrite() }
            snapshotMutex.withLock { saveCurrentCache() }
            if (_state.value.scheduleDrafts.any { it.id == draftId }) {
                try {
                    ScheduleDraftStore.remove(getApplication(), ownerId, draftId)
                } catch (_: java.io.IOException) {
                    _state.update { it.copy(notice = "Actividad guardada. No se pudo quitar su borrador local.") }
                }
            }
            publishWidgetSnapshot()
        }
    }
    /**
     * Saves the activities chosen from a calendar file. Those that clash with the schedule (or with each
     * other) or are invalid are left out and counted, so one bad event does not block the rest.
     */
    override fun importSchedules(draftId: String, activities: List<ScheduleDto>) = perform {
        require(activities.isNotEmpty()) { "Elige al menos una actividad." }
        val ownerId = repository.userId()
        val zone = runCatching { ZoneId.of(_state.value.profile?.timezone) }.getOrDefault(ZoneId.systemDefault())
        val today = java.time.LocalDate.now(zone)
        require(activities.size <= com.example.findme.domain.model.IcsImport.MAX_ACTIVITIES) {
            "Elige eventos que sumen como máximo 200 actividades."
        }
        // Namespace new imports by account, and keep identifiers from older imports already owned here.
        val existing = _state.value.schedules
        val ownedIds = existing.filter { it.sourceId == null }.mapTo(mutableSetOf()) { it.id }
        val rowsToImport = activities.map { row ->
            if (row.id in ownedIds) row else row.copy(id = java.util.UUID.nameUUIDFromBytes(
                "ics:$ownerId:${row.id}".toByteArray(Charsets.UTF_8)).toString())
        }.distinctBy { it.id }
        val current = existing.filterNot { row -> rowsToImport.any { it.id == row.id } }
        val accepted = mutableListOf<ScheduleDto>()
        var left = 0
        rowsToImport.forEach { activity ->
            val invalid = validateSchedule(activity.dayOfWeek, activity.startTime, activity.endTime, activity.title, activity.endsNextDay)
                ?: activity.oneOffDate?.let { com.example.findme.domain.model.validateOneOffDate(java.time.LocalDate.parse(it), today) }
            if (invalid != null || findScheduleConflict(current + accepted, activity) != null) left++
            else accepted += activity.copy(userId = ownerId)
        }
        if (accepted.isEmpty()) throw IllegalArgumentException("Ninguna actividad se pudo importar: todas coinciden con tu horario o no son válidas.")
        scheduleSync.beginWrite()
        try {
            val rows = repository.importSchedules(accepted).withPauses(_state.value.pauses)
            if (repository.auth.currentUserOrNull()?.id != ownerId) return@perform
            val ids = rows.map { it.id }.toSet()
            allSchedules = allSchedules.filterNot { it.id in ids } + rows
            _state.update { old -> old.copy(schedules = old.schedules.filterNot { it.id in ids } + rows, savedScheduleDraftId = draftId,
                notice = "Importadas ${rows.size} actividades" + if (left > 0) ". $left se omitieron por cruces o fechas no válidas." else ".") }
        } finally { scheduleSync.finishWrite() }
        snapshotMutex.withLock { saveCurrentCache() }
        publishWidgetSnapshot()
    }
    override fun importRoster(draftId: String, month: java.time.YearMonth, activities: List<ScheduleDto>) = perform {
        val ownerId = repository.userId()
        require(activities.all { it.userId == ownerId })
        val zone = runCatching { ZoneId.of(_state.value.profile?.timezone) }.getOrDefault(ZoneId.systemDefault())
        val plan = com.example.findme.domain.model.RosterImport.plan(_state.value.schedules, month, activities, ownerId,
            java.time.LocalDate.now(zone))
        activities.firstNotNullOfOrNull { validateSchedule(it.dayOfWeek, it.startTime, it.endTime, it.title, it.endsNextDay) }
            ?.let { throw IllegalArgumentException(it) }
        // Each step is shown as soon as the server accepts it, so a retry after a failure continues from there.
        fun show(removed: List<String>, saved: List<ScheduleDto>) {
            val ids = removed.toSet() + saved.map { it.id }
            allSchedules = allSchedules.filterNot { it.id in ids } + saved
            _state.update { old -> old.copy(schedules = old.schedules.filterNot { it.id in ids } + saved) }
        }
        scheduleSync.beginWrite()
        try {
            repository.deleteSchedules(plan.removeBefore)
            show(plan.removeBefore, emptyList())
            if (plan.save.isNotEmpty()) show(emptyList(), repository.importSchedules(plan.save).withPauses(_state.value.pauses))
            repository.deleteSchedules(plan.removeAfter)
            if (repository.auth.currentUserOrNull()?.id != ownerId) return@perform
            show(plan.removeAfter, emptyList())
            val parts = listOfNotNull(
                plan.save.size.takeIf { it > 0 }?.let { if (it == 1) "1 turno guardado" else "$it turnos guardados" },
                plan.removed.takeIf { it > 0 }?.let { if (it == 1) "1 anterior quitado" else "$it anteriores quitados" },
                plan.clashes.size.takeIf { it > 0 }?.let { if (it == 1) "1 omitido por cruce" else "$it omitidos por cruce" })
            _state.update { it.copy(savedScheduleDraftId = draftId,
                notice = if (parts.isEmpty()) "Tu horario ya estaba al día con el rol." else parts.joinToString(", ") + ".") }
        } finally { scheduleSync.finishWrite() }
        snapshotMutex.withLock { saveCurrentCache() }
        publishWidgetSnapshot()
    }
    override fun changeScheduleOccurrence(draftId: String, id: String, originalDate: String, change: ScheduleException?) =
        changeOccurrence(draftId, id, originalDate, change, null)

    override fun endActivityNow(id: String, originalDate: String) {
        val zone = runCatching { ZoneId.of(_state.value.profile?.timezone) }.getOrDefault(ZoneId.systemDefault())
        val now = java.time.ZonedDateTime.now(zone)
        val occurrence = _state.value.schedules.occurrencesOn(now.toLocalDate(), zone)
            .firstOrNull { it.schedule.id == id && it.originalDate.toString() == originalDate } ?: return
        val change = com.example.findme.domain.model.EndEarly.change(occurrence, now) ?: return
        changeOccurrence(java.util.UUID.randomUUID().toString(), id, originalDate, change,
            "Actividad terminada por hoy. Puedes restaurarla desde «Solo esta fecha».")
    }

    private fun changeOccurrence(draftId: String, id: String, originalDate: String, change: ScheduleException?, notice: String?) = perform {
        val ownerId = repository.userId()
        scheduleSync.beginWrite()
        try {
            val followed = _state.value.schedules.any { it.id == id && it.sourceId != null }
            val activity = if (followed) repository.changeFollowedOccurrence(id, originalDate, change)
                else repository.changeScheduleOccurrence(id, originalDate, change)
            val updated = listOf(activity).withPauses(_state.value.pauses).single()
            if (repository.auth.currentUserOrNull()?.id != ownerId) return@perform
            allSchedules = allSchedules.map { if (it.id == id) updated else it }
            _state.update { old -> old.copy(
                schedules = old.schedules.map { if (it.id == id) updated else it },
                savedScheduleDraftId = draftId,
                notice = when {
                    change == null -> "Actividad semanal restaurada."
                    change.cancelled -> "Actividad cancelada solo para esa fecha."
                    else -> "Actividad reprogramada solo para esa fecha."
                }
            ) }
        } finally {
            scheduleSync.finishWrite()
        }
        snapshotMutex.withLock { saveCurrentCache() }
        publishWidgetSnapshot()
    }

    override fun addPause(draftId: String, title: String, start: String, end: String) = perform {
        val zone = runCatching { ZoneId.of(_state.value.profile?.timezone) }.getOrDefault(ZoneId.systemDefault())
        com.example.findme.domain.model.validatePause(title,
            runCatching { java.time.LocalDate.parse(start) }.getOrNull(), runCatching { java.time.LocalDate.parse(end) }.getOrNull(),
            java.time.LocalDate.now(zone))?.let { throw IllegalArgumentException(it) }
        val owner = repository.userId()
        val pause = repository.addPause(title, start, end)
        if (repository.auth.currentUserOrNull()?.id != owner) return@perform
        replacePauses(_state.value.pauses.filterNot { it.id == pause.id } + pause)
        _state.update { it.copy(savedScheduleDraftId = draftId, notice = "Tu horario queda en pausa: ${pause.title}.") }
    }
    override fun deletePause(id: String) = perform {
        val owner = repository.userId()
        repository.deletePause(id)
        if (repository.auth.currentUserOrNull()?.id != owner) return@perform
        replacePauses(_state.value.pauses.filterNot { it.id == id })
        _state.update { it.copy(notice = "Pausa eliminada. Tu horario vuelve a aplicarse esas fechas.") }
    }
    override fun notifyWhenFree(personId: String) = perform {
        repository.addFreeAlert(personId)
        val name = _state.value.profiles.find { it.id == personId }?.let(_state.value.controls::nameOf) ?: "esa persona"
        _state.update { old -> old.copy(freeAlerts = old.freeAlerts.filterNot { it.targetId == personId } +
            FreeAlert(repository.userId(), personId, Instant.now().plusSeconds(86400).toString()),
            notice = "Te avisaremos cuando $name quede libre, durante las próximas 24 horas.") }
    }
    override fun cancelFreeAlert(personId: String) = perform {
        repository.removeFreeAlert(personId)
        _state.update { old -> old.copy(freeAlerts = old.freeAlerts.filterNot { it.targetId == personId }, notice = "Aviso cancelado.") }
    }

    override fun createGroupPlanPoll(id: String, group: String, title: String, options: List<Instant>, duration: Int) = perform {
        repository.createGroupPlanPoll(id, group, title, options, duration)
        refreshAfterSave("Votación publicada en Planes de grupo.")
        _state.update { it.copy(savedScheduleDraftId = id) }
    }

    override fun voteGroupPlanPoll(id: String, option: Int, available: Boolean) = perform {
        repository.voteGroupPlanPoll(id, option, available)
        refreshAfterSave("Voto guardado.")
    }

    override fun deleteGroupPlanPoll(id: String) = perform {
        repository.deleteGroupPlanPoll(id)
        refreshAfterSave("Votación eliminada.")
    }

    override fun proposePlan(draftId: String, personId: String, title: String, location: String, start: Instant, end: Instant) = perform {
        com.example.findme.domain.model.Plans.validate(title, start, end, Instant.now())?.let { throw IllegalArgumentException(it) }
        val owner = repository.userId()
        val plan = repository.proposePlan(personId, title, location, start, end)
        if (repository.auth.currentUserOrNull()?.id != owner) return@perform
        val name = _state.value.profiles.find { it.id == personId }?.let(_state.value.controls::nameOf) ?: "esa persona"
        _state.update { old -> old.copy(plans = old.plans + plan, savedScheduleDraftId = draftId,
            notice = "Propuesta enviada a $name. Te avisaremos cuando responda.") }
    }
    override fun proposePlanTime(draftId: String, id: String, start: Instant, end: Instant) = perform {
        val owner = repository.userId()
        val plan = repository.proposePlanTime(id, start, end)
        if (repository.auth.currentUserOrNull()?.id != owner) return@perform
        _state.update { old -> old.copy(plans = old.plans.map { if (it.id == id) plan else it },
            savedScheduleDraftId = draftId, notice = "Nueva hora propuesta.") }
    }

    override fun answerPlanTime(id: String, accept: Boolean, start: String, end: String) = perform {
        val owner = repository.userId()
        val plan = repository.answerPlanTime(id, accept, start, end)
        if (repository.auth.currentUserOrNull()?.id != owner) return@perform
        _state.update { old -> old.copy(plans = old.plans.map { if (it.id == id) plan else it }) }
        refreshAfterSave(if (accept) "Plan actualizado en ambos horarios." else "Respuesta enviada.")
    }

    override fun answerPlan(id: String, accept: Boolean) = perform {
        val plan = repository.answerPlan(id, accept)
        _state.update { old -> old.copy(plans = old.plans.map { if (it.id == id) plan else it }) }
        // Accepting added the activity to the schedule; load it.
        refreshAfterSave(if (accept) "Plan aceptado. Ya está en tu horario." else "Respuesta enviada.")
    }
    override fun cancelPlan(id: String) = perform {
        val accepted = _state.value.plans.any { it.id == id && it.status == "accepted" }
        val plan = repository.cancelPlan(id)
        _state.update { old -> old.copy(plans = old.plans.map { if (it.id == id) plan else it }) }
        refreshAfterSave(if (accepted) "Plan cancelado. Se quitó de los horarios de ambos." else "Propuesta cancelada.")
    }

    override fun saveGroup(draftId: String, id: String?, name: String, members: Set<String>) = perform {
        require(members.isNotEmpty()) { "Elige al menos una persona para el grupo." }
        val owner = repository.userId()
        val current = id?.let { _state.value.membersOf(it).toSet() }.orEmpty()
        val group = repository.saveGroup(id, name, members, current)
        if (repository.auth.currentUserOrNull()?.id != owner) return@perform
        _state.update { old -> old.copy(groups = old.groups.filterNot { it.id == group.id } + group,
            groupMembers = old.groupMembers.filterNot { it.groupId == group.id } + members.map { PersonGroupMember(group.id, it) },
            savedScheduleDraftId = draftId, notice = "Grupo «${group.name}» guardado.") }
    }
    override fun deleteGroup(id: String) = perform {
        repository.deleteGroup(id)
        _state.update { old -> old.copy(groups = old.groups.filterNot { it.id == id },
            groupMembers = old.groupMembers.filterNot { it.groupId == id }, notice = "Grupo eliminado.") }
    }
    override fun sendToGroup(groupId: String, message: QuickMessage) = perform {
        val state = _state.value
        val group = state.groups.find { it.id == groupId } ?: return@perform
        val recipients = state.membersOf(groupId).filter { member -> state.connections.any { it.otherPerson(state.profile?.id.orEmpty()) == member } }
        require(recipients.isNotEmpty()) { "Este grupo ya no tiene personas conectadas." }
        repository.sendSignals(recipients, message.message)
        _state.update { it.copy(notice = "Mensaje enviado a ${recipients.size} personas de «${group.name}». Se conserva durante 24 horas.") }
    }

    private suspend fun activateAutoPlaces(owner: String) {
        if (repository.auth.accountId() != owner) return
        // Opening the app is enough to move a place an older version saved as your status.
        runCatching { AutoPlaces.moveLegacyStatus(getApplication(), owner) }
        runCatching { AutoPlaces.register(getApplication(), owner) }
        runCatching { AutoPlaces.reconcile(getApplication(), locate = true) }
    }
    /** Saved places are home addresses and the like: they do not outlive the session on this phone. */
    private suspend fun forgetAutoPlaces(owner: String? = repository.auth.currentUserOrNull()?.id) {
        owner ?: return
        // While the session exists (signing out): nobody should keep seeing where you were.
        runCatching { repository.clearPlace() }
        runCatching {
            com.example.findme.places.AutoPlaces.places(getApplication(), owner).forEach {
                com.example.findme.places.AutoPlaces.remove(getApplication(), owner, it.id)
            }
            com.example.findme.places.AutoPlaces.register(getApplication(), null)
        }
    }
    override fun addAutoPlace(label: String, radius: Float, at: com.example.findme.places.AutoPlaces.Found?, category: String?) = perform {
        com.example.findme.places.AutoPlaces.validateLabel(label)?.let { throw IllegalArgumentException(it) }
        val owner = repository.userId()
        val (latitude, longitude) = at?.let { it.latitude to it.longitude }
            ?: com.example.findme.places.AutoPlaces.currentLocation(getApplication())?.let { it.latitude to it.longitude }
            ?: throw IllegalArgumentException("No pudimos saber dónde estás. Activa la ubicación del teléfono e inténtalo de nuevo.")
        val places = com.example.findme.places.AutoPlaces.add(getApplication(), owner, label, latitude, longitude, radius, at?.address, category)
        if (repository.auth.accountId() != owner) return@perform
        _state.update { it.copy(autoPlaces = places, notice = "Lugar guardado. Al llegar compartiremos «${label.trim()}».") }
        refreshPlaceStatus(owner)
    }

    /** Local storage completes the form; Play services and the network must not delay that confirmation. */
    private fun refreshPlaceStatus(owner: String) {
        viewModelScope.launch {
            if (repository.auth.currentUserOrNull()?.id != owner) return@launch
            runCatching { com.example.findme.places.AutoPlaces.register(getApplication(), owner) }
            runCatching { com.example.findme.places.AutoPlaces.reconcile(getApplication(), locate = true) }
            runCatching { load() }
        }
    }
    override suspend fun searchAddress(query: String) =
        runCatching { com.example.findme.places.AutoPlaces.search(getApplication(), query) }.getOrDefault(emptyList())
    override fun setAttendance(enabled: Boolean) {
        val id = repository.auth.currentUserOrNull()?.id ?: return
        val zone = runCatching { ZoneId.of(_state.value.profile?.timezone) }.getOrDefault(ZoneId.systemDefault())
        viewModelScope.launch {
            preferences.setAttendance(id, enabled, java.time.LocalDate.now(zone).toString())
            if (enabled) {
                runCatching { com.example.findme.attendance.AttendanceTracker.check(getApplication()) }
                refreshAttendance()
            } else {
                com.example.findme.attendance.AttendanceCheckWorker.cancel(getApplication())
                _state.update { it.copy(attendance = emptyList()) }
            }
        }
    }
    override fun refreshAttendance() {
        val id = repository.auth.currentUserOrNull()?.id ?: return
        viewModelScope.launch {
            val settings = preferences.settings(id).first()
            val since = settings.attendanceSince?.takeIf { settings.attendance } ?: return@launch
            val records = readSection("attendance") { repository.attendance(since) } ?: return@launch
            if (repository.auth.currentUserOrNull()?.id == id) _state.update { it.copy(attendance = records) }
        }
    }
    override fun markAttendance(scheduleId: String, date: String, present: Boolean?) = perform {
        val id = repository.userId()
        val saved = if (present == null) { repository.clearAttendance(scheduleId, date); null }
            else repository.recordAttendance(scheduleId, date,
                if (present) ActivityAttendance.PRESENT else ActivityAttendance.ABSENT, ActivityAttendance.MANUAL)
        if (repository.auth.currentUserOrNull()?.id != id) return@perform
        _state.update { old -> old.copy(attendance = old.attendance
            .filterNot { it.scheduleId == scheduleId && it.occurrenceDate == date } + listOfNotNull(saved)) }
    }
    override fun setStreetStatus(enabled: Boolean) {
        val id = repository.auth.currentUserOrNull()?.id ?: return
        viewModelScope.launch {
            preferences.setStreetStatus(id, enabled)
            // Turning it on checks where the phone is now; turning it off removes only «En la calle».
            runCatching { com.example.findme.places.AutoPlaces.reconcile(getApplication(), locate = enabled) }
        }
    }
    override fun removeAutoPlace(id: String) = perform {
        val owner = repository.userId()
        val places = com.example.findme.places.AutoPlaces.remove(getApplication(), owner, id)
        if (repository.auth.accountId() != owner) return@perform
        _state.update { it.copy(autoPlaces = places, notice = "Lugar quitado.") }
        refreshPlaceStatus(owner)
    }
    /** After the location permission changes, so the geofences match what Android now allows. */
    override fun refreshAutoPlaces() {
        viewModelScope.launch {
            val owner = repository.auth.accountId() ?: return@launch
            activateAutoPlaces(owner)
        }
    }

    /** Applies the new pauses to every loaded schedule, then saves the cache and refreshes the widget and reminders. */
    private suspend fun replacePauses(pauses: List<SchedulePause>) {
        allSchedules = allSchedules.withPauses(pauses)
        _state.update { old -> old.copy(pauses = pauses, schedules = old.schedules.withPauses(pauses),
            personSchedules = old.personSchedules.withPauses(pauses), othersSchedules = old.othersSchedules.withPauses(pauses)) }
        snapshotMutex.withLock { saveCurrentCache() }
        publishWidgetSnapshot()
    }

    override fun undoDelete(id: String) {
        _state.update { it.copy(deleting = it.deleting - id) }
    }

    override fun deleteSchedule(id: String) {
        val row = _state.value.schedules.find { it.id == id } ?: return
        val owner = _state.value.profile?.id ?: return
        if (id in _state.value.deleting) return
        _state.update { it.copy(deleting = it.deleting + (id to row.title)) }
        viewModelScope.launch {
            delay(6_000)
            while (_state.value.busy && id in _state.value.deleting) delay(150)
            if (id !in _state.value.deleting || _state.value.profile?.id != owner) return@launch
            undoDelete(id)
            if (_state.value.schedules.find { it.id == id } == row) commitDeletion(id, owner)
            else _state.update { it.copy(notice = "La actividad cambió. Revisa el horario antes de eliminarla.") }
        }
    }

    private fun commitDeletion(id: String, owner: String) = perform {
        if (repository.userId() != owner) return@perform
        val ownerId = repository.userId()
        scheduleSync.beginWrite()
        try {
            if (_state.value.schedules.any { it.id == id && it.sourceId != null }) {
                repository.deleteFollowedActivity(id)
            } else {
                repository.deleteSchedule(id)
            }
            if (repository.auth.currentUserOrNull()?.id != ownerId) return@perform
            allSchedules = allSchedules.filterNot { it.id == id }
            _state.update { old -> old.copy(
                schedules = old.schedules.filterNot { it.id == id },
                notice = "Actividad eliminada."
            ) }
        } finally { scheduleSync.finishWrite() }
        snapshotMutex.withLock { saveCurrentCache() }
        publishWidgetSnapshot()
    }
    override fun saveQuickStatus(status: QuickStatus) = perform {
        val owner = repository.userId()
        preferences.saveQuickStatus(owner, status.copy(text = status.text.trim()))
        _state.update { it.copy(notice = "Atajo guardado en Hoy.") }
    }

    override fun deleteQuickStatus(text: String) = perform {
        preferences.deleteQuickStatus(repository.userId(), text)
    }

    override fun setStatus(text: String, minutes: Long) = perform {
        // First, so removing a place saved as a status by an older version cannot remove this one.
        com.example.findme.places.AutoPlaces.moveLegacyStatus(getApplication(), repository.userId())
        repository.setStatus(text, minutes)
        refreshAfterSave("Estado actualizado.")
    }
    override fun clearStatus() = perform {
        com.example.findme.places.AutoPlaces.moveLegacyStatus(getApplication(), repository.userId())
        repository.clearStatus()
        refreshAfterSave("Se muestra tu horario de nuevo.")
    }
    override fun invite() = perform {
        val invitation = repository.createInvitation()
        _state.update { it.copy(invitation = invitation) }
    }
    override fun accept(code: String) = perform {
        repository.acceptInvitation(code)
        refreshAfterSave("Conexión establecida.")
    }
    override fun disconnect(id: String) = perform {
        val connection = _state.value.connections.find { it.id == id }
        val owner = repository.userId()
        repository.disconnect(id)
        if (repository.auth.currentUserOrNull()?.id != owner) return@perform
        val removed = connection?.otherPerson(owner)
        if (removed != null) {
            allSchedules = allSchedules.filterNot { it.userId == removed }
            allStatuses = allStatuses.filterNot { it.userId == removed }
            _state.update { old ->
                val wasSelected = old.selectedPerson?.id == removed
                old.copy(connections = old.connections.filterNot { it.id == id },
                    incomingVisibility = old.incomingVisibility - removed,
                    profiles = old.profiles.filterNot { it.id == removed },
                    othersSchedules = old.othersSchedules.filterNot { it.userId == removed },
                    othersStatuses = old.othersStatuses.filterNot { it.userId == removed },
                    groupMembers = old.groupMembers.filterNot { it.memberId == removed },
                    preferences = old.preferences.filterNot { it.connectionId == id },
                    selectedPerson = if (wasSelected) null else old.selectedPerson,
                    personSchedules = if (wasSelected) emptyList() else old.personSchedules,
                    personStatuses = if (wasSelected) emptyList() else old.personStatuses)
            }
            readSection("local cache after disconnecting") { AccountCache.clear(getApplication()) }
            cacheWrites.reset()
            publishWidgetSnapshot()
        }
        refreshAfterSave("Conexión eliminada.")
    }
    override suspend fun sharedSchedulesForAvailability(contactId: String): SharedSchedules? {
        val owner = repository.userId()
        val result = repository.sharedSchedulesForAvailability(contactId)
        return result.takeIf { repository.auth.currentUserOrNull()?.id == owner }
    }

    override fun requestScheduleFollow(leaderId: String) = perform {
        repository.requestScheduleFollow(leaderId)
        refreshAfterSave("Solicitud enviada.")
    }

    override fun approveScheduleFollow(id: String) = perform {
        repository.approveScheduleFollow(id)
        refreshAfterSave("Solicitud aceptada.")
    }

    override fun endScheduleFollow(id: String, keepAll: Boolean?) = perform {
        if (keepAll == null) repository.endScheduleFollow(id)
        else repository.detachScheduleFollow(id, keepAll)
        refreshAfterSave("Sincronización finalizada.")
    }

    override fun applyFollowedActivities(requestId: String, add: Set<String>, remove: Set<String>) = perform {
        if (add.isEmpty() && remove.isEmpty()) return@perform
        repository.applyFollowedActivities(requestId, add, remove)
        refreshAfterSave(followedChangeNotice(add.size, remove.size))
    }

    override fun selectPerson(profile: AccountProfile) = perform {
        val schedules = repository.schedules(profile.id).withPauses(_state.value.pauses)
        val statuses = repository.overrides(profile.id)
        _state.update { it.copy(selectedPerson = profile, personSchedules = schedules, personStatuses = statuses) }
    }
    override fun saveMessage(label: String, message: String) = perform {
        repository.saveQuickMessage(label, message)
        refreshAfterSave("Mensaje rápido creado.")
    }
    override fun deleteMessage(id: String) = perform {
        repository.deleteQuickMessage(id)
        _state.update { old -> old.copy(messages = old.messages.filterNot { it.id == id }) }
        refreshAfterSave("Mensaje rápido eliminado.")
    }
    override fun saveConnectionPreference(preference: ConnectionPreference) = perform {
        repository.saveConnectionPreference(preference)
        _state.update { old -> old.copy(preferences = old.preferences
            .filterNot { it.connectionId == preference.connectionId } + preference) }
        refreshAfterSave("Preferencias guardadas.")
    }
    /** Outside [perform]: a refresh in progress must not swallow the tap, and it needs no busy state. */
    override fun markSignalRead(id: String) {
        viewModelScope.launch {
            try {
                repository.markSignalRead(id)
                val now = Instant.now().toString()
                _state.update { old -> old.copy(signals = old.signals.map { if (it.id == id && it.readAt == null) it.copy(readAt = now) else it }) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                android.util.Log.w("AccountViewModel", "Message not marked as read (${error.javaClass.simpleName})")
            }
        }
    }
    override fun deleteSignal(id: String) = perform {
        repository.deleteSignal(id)
        _state.update { old -> old.copy(signals = old.signals.filterNot { it.id == id }, notice = "Mensaje borrado.") }
    }
    override fun changePassword(current: String, new: String, confirmation: String) = perform {
        require(new == confirmation) { "Las contraseñas no coinciden." }
        val username = requireNotNull(_state.value.profile?.username) { "Elige un nombre de usuario antes de cambiar la contraseña." }
        repository.changePassword(username, current, new)
        _state.update { it.copy(notice = "Contraseña actualizada.") }
    }
    override fun deleteAccount(password: String) = perform {
        val owner = repository.userId()
        repository.deleteAccount(password)
        ScheduleDraftStore.clear(getApplication(), owner)
        forgetAutoPlaces(owner)
        _state.value = AccountState(initializing = false, notice = "Tu cuenta y tus datos se eliminaron.")
        com.example.findme.widget.WidgetStore.clear(getApplication())
        forgetWrites()
    }
    override fun exportData(): String? {
        val state = _state.value
        val profile = state.profile ?: return null
        return com.example.findme.domain.model.AccountExport.build(profile, state.schedules, state.statuses, state.messages,
            state.connections, state.profiles, state.signals, Instant.now().toString(), state.pauses, state.groups, state.groupMembers, state.attendance)
    }
    override fun exportFinished(saved: Boolean) {
        _state.update { it.copy(notice = if (saved) "Copia de tus datos guardada." else null,
            error = if (saved) null else "No se pudo guardar la copia de tus datos.") }
    }
    override fun send(message: QuickMessage) {
        val recipient = _state.value.selectedPerson ?: return
        perform {
            repository.sendSignal(recipient.id, message.message)
            _state.update { it.copy(notice = "Mensaje enviado a ${_state.value.controls.nameOf(recipient)}. Se conserva durante 24 horas.") }
        }
    }
}
