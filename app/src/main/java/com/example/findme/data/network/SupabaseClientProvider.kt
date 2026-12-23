package com.example.findme.data.network

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.annotations.SupabaseExperimental
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.FlowType
import io.github.jan.supabase.auth.SessionManager
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.realtime.Realtime
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout

object SupabaseClientProvider {
    const val SUPABASE_URL = "https://ymqsgxmpqushzghkoncg.supabase.co"
    const val SUPABASE_ANON_KEY = "sb_publishable_zhBa9OeaMLNM94ZnGM0Xjw_Q5Z6jzu0"

    /** One OkHttp engine (connection pool, TLS sessions, threads) shared by every client. */
    private val engine: HttpClientEngine by lazy { OkHttp.create() }

    internal val backend by lazy { NearSupabase(SUPABASE_URL, SUPABASE_ANON_KEY, engine) }
    val auth get() = backend.auth
    val client get() = backend.client

    /** For the Edge Functions called before a session exists (login and registration). */
    val functionsHttp: HttpClient by lazy {
        HttpClient(engine) {
            install(HttpTimeout) { requestTimeoutMillis = 45_000; connectTimeoutMillis = 15_000 }
        }
    }
}

internal class NearSupabase(
    url: String,
    key: String,
    engine: HttpClientEngine,
    storedSessions: SessionManager? = null,
) {
    val auth: Auth by lazy {
        createSupabaseClient(url, key) {
            httpEngine = engine
            install(Auth) {
                flowType = FlowType.PKCE
                sessionManager = storedSessions
                alwaysAutoRefresh = false
                enableLifecycleCallbacks = false
            }
        }.auth
    }

    val sessions by lazy { SessionRefresh(auth) }

    // The SDK only allows a custom access-token provider on a client without Auth installed.
    @OptIn(SupabaseExperimental::class)
    val client: SupabaseClient by lazy {
        createSupabaseClient(url, key) {
            httpEngine = engine
            accessToken = { sessions.accessToken() }
            install(Postgrest) { requireValidSession = true }
            install(Realtime) { requireValidSession = true }
        }
    }
}
