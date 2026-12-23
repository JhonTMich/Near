package com.example.findme.data.network

import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.exception.AuthErrorCode
import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.auth.status.SessionSource
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal class SessionRefresh(private val auth: Auth) {
    private val mutex = Mutex()
    private var retry: Retry? = null

    suspend fun accessToken(): String? = withFreshSession { it?.accessToken }

    // Session replacements and explicit sign-out share the lock with renewal.
    suspend fun <T> withAuth(action: suspend Auth.() -> T): T {
        auth.awaitInitialization()
        return mutex.withLock { auth.action() }
    }

    suspend fun <T> withFreshSession(action: suspend Auth.(UserSession?) -> T): T {
        auth.awaitInitialization()
        val owner = auth.currentUserOrNull()?.id
        return mutex.withLock {
            val session = auth.currentSessionOrNull()?.takeIf { owner != null && it.user?.id == owner }
            auth.action(session?.let { renewIfNeeded(it) })
        }
    }

    private suspend fun renewIfNeeded(session: UserSession): UserSession? {
        val renewBefore = minOf(5.minutes, session.expiresIn.seconds / 5)
        if (session.expiresAt > Clock.System.now() + renewBefore) return session
        if (retry?.let { it.sessionToken == session.refreshToken && it.after.hasNotPassedNow() } == true) {
            return stillUsable(session)
        }

        // A cancelled screen or worker must let an in-flight rotation finish saving its new token.
        return withContext(NonCancellable) {
            val refreshed = try {
                auth.refreshSession(session.refreshToken)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (error is AuthRestException && error.errorCode in rejectedSessions) {
                    retry = null
                    auth.clearSession()
                    return@withContext null
                }
                retry = Retry(session.refreshToken, TimeSource.Monotonic.markNow() + 10.seconds)
                return@withContext stillUsable(session)
            }
            auth.importSession(refreshed, autoRefresh = false, source = SessionSource.Refresh(session))
            retry = null
            refreshed
        }
    }

    private fun stillUsable(session: UserSession): UserSession {
        check(session.expiresAt > Clock.System.now()) { "No se pudo renovar la sesión. Inténtalo de nuevo." }
        return session
    }

    private data class Retry(val sessionToken: String, val after: ComparableTimeMark)

    private companion object {
        val rejectedSessions = setOf(
            AuthErrorCode.RefreshTokenAlreadyUsed,
            AuthErrorCode.RefreshTokenNotFound,
            AuthErrorCode.SessionExpired,
            AuthErrorCode.SessionNotFound,
            AuthErrorCode.UserNotFound,
            AuthErrorCode.UserBanned,
        )
    }
}
