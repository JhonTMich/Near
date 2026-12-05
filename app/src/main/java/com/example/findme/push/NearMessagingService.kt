package com.example.findme.push

import android.content.Context
import com.example.findme.data.local.AccountSettingsRepository
import com.example.findme.data.network.SupabaseClientProvider
import com.example.findme.data.network.accountId
import io.github.jan.supabase.auth.auth
import com.example.findme.util.NotificationHelper
import com.example.findme.widget.WidgetStore
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Receives the pushes sent by the send-push function, also while Near is closed. */
class NearMessagingService : FirebaseMessagingService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        scope.launch {
            val auth = SupabaseClientProvider.client.auth
            auth.awaitInitialization()
            if (auth.currentUserOrNull() != null) PushTokens.register(token)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        // Runs on a background thread with a short time budget.
        runBlocking { withTimeoutOrNull(8_000) { show(applicationContext, message.data) } }
        // A status, activity, plan or schedule changed on the server: bring the cache (widgets, reminders)
        // up to date now, also when this alert is switched off, instead of waiting until Near is opened.
        if (message.data["type"] != null && message.data["type"] != "message")
            runCatching { com.example.findme.widget.GlanceWidgetWorker.enqueueRefresh(applicationContext, latest = true) }
    }

    companion object {
        @Volatile
        internal var accountScreenVisible = false
            private set

        internal suspend fun observeAccountScreen(observe: suspend () -> Unit) {
            accountScreenVisible = true
            try {
                observe()
            } finally {
                accountScreenVisible = false
            }
        }

        suspend fun show(context: Context, data: Map<String, String>) {
            val alert = PushAlerts.from(data) ?: return
            val auth = SupabaseClientProvider.client.auth
            auth.awaitInitialization()
            // Also while the token is being renewed: the alert only needs the cache, not the network.
            val owner = auth.accountId() ?: return
            if (owner != data["recipient_id"]) return
            val people = WidgetStore.data(context)?.takeIf { it.owner == owner }?.profiles.orEmpty()
            // Only people this account is connected to (and still sees) can alert it.
            if (people.none { it.id == alert.person }) return
            val settings = AccountSettingsRepository(context).settings(owner).first()
            if (auth.accountId() != owner || !PushAlerts.shouldShow(alert, settings, accountScreenVisible)) return
            // A received message can be answered from the notification.
            val reply = if (data["type"] == "message") NotificationHelper.Reply(owner, alert.person,
                MessageReplies.suggestions(context, owner)) else null
            NotificationHelper.show(context, alert.channel, alert.id, alert.title, alert.text, reply,
                alertAgain = data["type"] == "plan_cancelled")
        }
    }
}
