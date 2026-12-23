package com.example.findme

import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.findme.data.network.NearSupabase
import com.example.findme.data.repository.AccountRepository
import com.example.findme.ui.screen.account.AccountContent
import com.example.findme.ui.screen.account.AccountViewModel
import com.example.findme.ui.theme.NearTheme
import io.github.jan.supabase.auth.MemorySessionManager
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.auth.user.UserSession
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class SessionReopeningTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val owner = UUID.randomUUID().toString()
    private val storage = MemorySessionManager()
    private val refreshes = AtomicInteger()
    private val restTokens = ConcurrentLinkedQueue<String>()
    private val firstRefreshStatus = AtomicReference(HttpStatusCode.OK)
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val engine = MockEngine { request ->
        val path = request.url.encodedPath
        when {
            path == "/auth/v1/token" && request.url.parameters["grant_type"] == "refresh_token" -> {
                val attempt = refreshes.incrementAndGet()
                // Hold the first response while Near's parallel reads all request credentials.
                delay(300)
                val initial = firstRefreshStatus.get()
                val status = when (attempt) {
                    1 -> initial
                    2 -> if (initial == HttpStatusCode.ServiceUnavailable) HttpStatusCode.OK else HttpStatusCode.BadRequest
                    else -> HttpStatusCode.BadRequest
                }
                when (status) {
                    HttpStatusCode.ServiceUnavailable -> {
                        respond("""{"error_code":"unexpected_failure","msg":"Unavailable"}""", HttpStatusCode.ServiceUnavailable, json)
                    }
                    HttpStatusCode.BadRequest -> {
                        respond("""{"error_code":"refresh_token_already_used","msg":"Invalid Refresh Token: Already Used"}""", HttpStatusCode.BadRequest, json)
                    }
                    else -> respond(
                        """{"access_token":"new-access","refresh_token":"new-refresh","expires_in":3600,"token_type":"bearer","user":{"id":"$owner","aud":"authenticated"}}""",
                        headers = json,
                    )
                }
            }
            path.startsWith("/rest/v1/") -> {
                restTokens.add(request.headers[HttpHeaders.Authorization].orEmpty())
                val body = if (path == "/rest/v1/account_profiles") {
                    """[{"id":"$owner","display_name":"Cuenta de prueba","timezone":"${ZoneId.systemDefault()}","username":"cuenta_de_prueba"}]"""
                } else "[]"
                respond(body, headers = json)
            }
            else -> respond("{}", HttpStatusCode.NotFound, json)
        }
    }
    private val backend = NearSupabase("https://near.test", "sb_publishable_test", engine, storage)

    private fun reopen(): AccountViewModel {
        runBlocking {
            // This session was saved by a previous process, before the access token expired.
            storage.saveSession(UserSession(
                accessToken = "old-access",
                refreshToken = "old-refresh",
                expiresIn = 3600,
                tokenType = "bearer",
                user = UserInfo(id = owner, aud = "authenticated"),
                expiresAt = Clock.System.now() - 2.minutes,
            ))
        }
        val model = compose.runOnIdle {
            val activity = compose.activity
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    AccountViewModel(activity.application, AccountRepository(backend)) as T
            }
            ViewModelProvider(activity, factory)[AccountViewModel::class.java]
        }
        compose.setContent {
            NearTheme { AccountContent(model.state.collectAsStateWithLifecycle().value, model) }
        }
        return model
    }

    @After fun closeClients() {
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
        runBlocking {
            backend.client.close()
            backend.auth.supabaseClient.close()
        }
        engine.close()
    }

    @Test fun reopeningWithExpiredTokenRenewsOnceAndOpensTheAccount() {
        val model = reopen()
        compose.waitUntil(15_000) { model.state.value.profile?.id == owner && !model.state.value.busy }

        compose.onNodeWithTag("near-heading-Hoy").assertIsDisplayed()
        compose.onNodeWithText("Entrar").assertDoesNotExist()
        assertTrue(restTokens.size > 10)
        assertTrue(restTokens.all { it == "Bearer new-access" })
        assertEquals(1, refreshes.get())
        assertEquals("new-refresh", runBlocking { storage.loadSessionOrNull()?.refreshToken })
    }

    @Test fun temporaryRenewalFailureKeepsTheAccountAndCanRetry() {
        firstRefreshStatus.set(HttpStatusCode.ServiceUnavailable)
        val model = reopen()
        compose.waitUntil(15_000) { model.state.value.syncIssue && !model.state.value.busy }

        compose.onNodeWithText("Reintentar sincronización").assertIsDisplayed()
        compose.onNodeWithText("Entrar").assertDoesNotExist()
        assertEquals(1, refreshes.get())
        assertTrue(restTokens.isEmpty())
        assertEquals("old-refresh", runBlocking { storage.loadSessionOrNull()?.refreshToken })

        // A server outage leaves the old credentials intact and throttles the next attempt.
        runBlocking { delay(10_100) }
        compose.runOnIdle { model.refresh() }
        compose.waitUntil(15_000) { model.state.value.profile?.id == owner && !model.state.value.busy }
        compose.onNodeWithTag("near-heading-Hoy").assertIsDisplayed()
        compose.onNodeWithText("Entrar").assertDoesNotExist()
        assertEquals(2, refreshes.get())
    }

    @Test fun revokedSessionReturnsToLoginWithoutSendingAccountRequests() {
        firstRefreshStatus.set(HttpStatusCode.BadRequest)
        val model = reopen()
        compose.waitUntil(15_000) { refreshes.get() == 1 && !model.state.value.initializing && !model.state.value.signedIn }

        compose.onNodeWithText("Entrar").assertIsDisplayed()
        assertTrue(restTokens.isEmpty())
        assertEquals(null, runBlocking { storage.loadSessionOrNull() })
    }
}
