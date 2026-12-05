package com.example.findme.data.network

import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.status.SessionStatus

/**
 * The account signed in on this phone, also while the SDK cannot renew an expired token: with no network
 * yet after the phone wakes up, or a server hiccup, the status is [SessionStatus.RefreshFailure] but the
 * session stays stored and the SDK keeps retrying. [Auth.currentUserOrNull] is null meanwhile, and taking
 * that as a sign-out wiped the cache, reminders and widget and showed the login screen.
 * Null only when there is no session at all.
 */
suspend fun Auth.accountId(): String? = when (val status = sessionStatus.value) {
    is SessionStatus.Authenticated -> status.session.user?.id
    is SessionStatus.RefreshFailure -> runCatching { sessionManager.loadSessionOrNull()?.user?.id }.getOrNull()
    else -> null
}

/** Signed in but the token could not be renewed yet: requests would fail, so wait and retry instead. */
val Auth.renewing: Boolean get() = sessionStatus.value is SessionStatus.RefreshFailure
