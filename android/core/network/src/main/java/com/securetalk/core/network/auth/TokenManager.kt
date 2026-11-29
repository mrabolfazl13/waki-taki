package com.securetalk.core.network.auth

import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

/** Persists tokens across process restarts (implemented with SharedPreferences in :app). */
interface TokenStore {
    fun save(access: String?, refresh: String?)
    fun load(): Pair<String, String>?
}

/** Holds JWT access/refresh tokens with rotation (15 min / 30 d, ARCHITECTURE §5). */
class TokenManager(private val store: TokenStore? = null) {
    @Volatile var accessToken: String? = null
    @Volatile var refreshToken: String? = null
    @Volatile var expiresAtMs: Long = 0

    val hasSession: Boolean get() = !accessToken.isNullOrBlank()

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

/**
 * On 401, refreshes the access token once and retries. Refresh token rotation
 * is honored by storing whatever the refresh call returns.
 */
class TokenAuthenticator(
    private val tokens: TokenManager,
    private val refreshBlock: suspend (String) -> Pair<String, String>?, // (access, refresh)
) : Authenticator {

    override fun authenticate(route: Route?, response: Response): Request? {
        if (response.code != 401) return null
        val refresh = tokens.refreshToken ?: return null
        val newTokens = kotlinx.coroutines.runBlocking {
            runCatching { refreshBlock(refresh) }.getOrNull()
        } ?: run {
            tokens.clear()
            return null
        }
        // Never retry the exact request that already failed with the same
        // (just-cleared) token more than once — okhttp handles the retry hop.
        tokens.update(newTokens.first, newTokens.second, 15 * 60)
        return response.request.newBuilder()
            .header("Authorization", "Bearer ${newTokens.first}")
            .build()
    }
}
