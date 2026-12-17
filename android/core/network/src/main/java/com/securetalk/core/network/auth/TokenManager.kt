package com.securetalk.core.network.auth

import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

/** Identity snapshot kept next to the tokens so a cold start can skip the login screen. */
data class PersistedSession(
    val userId: String,
    val deviceId: String,
    val displayName: String,
)

/** Persists tokens across process restarts (implemented with SharedPreferences in :app). */
interface TokenStore {
    fun save(access: String?, refresh: String?)
    fun load(): Pair<String, String>?

    fun saveSession(session: PersistedSession?) = Unit
    fun loadSession(): PersistedSession? = null
}

/** Holds JWT access/refresh tokens with rotation (15 min / 30 d, ARCHITECTURE §5). */
class TokenManager(private val store: TokenStore? = null) {
    @Volatile var accessToken: String? = null
    @Volatile var refreshToken: String? = null
    @Volatile var expiresAtMs: Long = 0

    val hasSession: Boolean get() = !accessToken.isNullOrBlank()

    fun loadSession(): PersistedSession? = store?.loadSession()

    fun saveSession(session: PersistedSession?) = store?.saveSession(session)

    init {
        // Restore a persisted session so the app keeps working after restart.
        store?.load()?.let { (access, refresh) ->
            accessToken = access
            refreshToken = refresh
            expiresAtMs = 0 // unknown; the authenticator refreshes on first 401
        }
    }

    fun update(access: String, refresh: String, expiresInSec: Long) {
        accessToken = access
        refreshToken = refresh
        expiresAtMs = System.currentTimeMillis() + expiresInSec * 1000
        store?.save(access, refresh)
    }

    fun clear() {
        accessToken = null
        refreshToken = null
        expiresAtMs = 0
        store?.save(null, null)
        store?.saveSession(null)
    }
}

/** Adds the bearer token to every API request. */
class AuthInterceptor(private val tokens: TokenManager) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val token = tokens.accessToken
        val request: Request = if (token.isNullOrBlank()) {
            chain.request()
        } else {
            chain.request().newBuilder()
                .header("Authorization", "Bearer $token")
                .build()
        }
        return chain.proceed(request)
    }
}

/** Outcome of an access-token refresh attempt. */
sealed interface RefreshOutcome {
    data class Success(val access: String, val refresh: String) : RefreshOutcome

    /** The server rejected the refresh token (401/403): the session is really over. */
    data object Rejected : RefreshOutcome

    /** No network / timeout: keep the session so offline mode still works. */
    data object Transient : RefreshOutcome
}

/**
 * On 401, refreshes the access token once and retries. Refresh token rotation
 * is honored by storing whatever the refresh call returns.
 *
 * A transient failure (no internet) MUST NOT clear the tokens: WakiTaki has to
 * keep working offline after a single login until an operator revokes access.
 */
class TokenAuthenticator(
    private val tokens: TokenManager,
    private val refreshBlock: suspend (String) -> RefreshOutcome,
) : Authenticator {

    override fun authenticate(route: Route?, response: Response): Request? {
        if (response.code != 401) return null
        val refresh = tokens.refreshToken ?: return null
        val outcome = kotlinx.coroutines.runBlocking {
            runCatching { refreshBlock(refresh) }.getOrDefault(RefreshOutcome.Transient)
        }
        val newTokens = when (outcome) {
            is RefreshOutcome.Success -> outcome
            RefreshOutcome.Transient -> return null // keep tokens, retry later
            RefreshOutcome.Rejected -> {
                tokens.clear()
                return null
            }
        }
        // Never retry the exact request that already failed with the same
        // (just-cleared) token more than once — okhttp handles the retry hop.
        tokens.update(newTokens.access, newTokens.refresh, 15 * 60)
        return response.request.newBuilder()
            .header("Authorization", "Bearer ${newTokens.access}")
            .build()
    }
}
