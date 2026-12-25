package com.securetalk.core.database.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "securetalk_settings")

/** App settings via Jetpack DataStore (Preferences). */
class SettingsRepository(private val context: Context) {

    data class Settings(
        val displayName: String = "",
        val apiBaseUrl: String = DEFAULT_API_BASE_URL,
        val defaultSpeaker: Boolean = false,
        val diagnosticsEnabled: Boolean = true,
        val onboarded: Boolean = false,
        /** Last confirmed local host endpoint, so offline mode survives a restart. */
        val localHostAddress: String = "",
        val localHostPort: Int = 0,
    ) {
        companion object {
            /** Server origin; REST/WS paths are appended by the transports. */
            const val DEFAULT_API_BASE_URL = "https://wakitaki.sadsirco.ir/"
        }
    }

    val settings: Flow<Settings> = context.settingsDataStore.data.map { prefs ->
        Settings(
            displayName = prefs[KEY_DISPLAY_NAME] ?: "",
            apiBaseUrl = prefs[KEY_API_BASE_URL] ?: Settings.DEFAULT_API_BASE_URL,
            defaultSpeaker = prefs[KEY_DEFAULT_SPEAKER] ?: false,
            diagnosticsEnabled = prefs[KEY_DIAGNOSTICS] ?: true,
            onboarded = prefs[KEY_ONBOARDED] ?: false,
            localHostAddress = prefs[KEY_LOCAL_HOST] ?: "",
            localHostPort = prefs[KEY_LOCAL_PORT] ?: 0,
        )
    }

    suspend fun setDisplayName(name: String) = context.settingsDataStore.edit { it[KEY_DISPLAY_NAME] = name }
    suspend fun setApiBaseUrl(url: String) {
        val normalized = normalizeServerUrl(url)
        // Mirror in plain SharedPreferences so the network layer can read the
        // selected origin synchronously at startup without runBlocking (T3-5).
        bootstrapPrefs.edit().putString(KEY_BOOTSTRAP_API_BASE_URL, normalized).apply()
        context.settingsDataStore.edit { it[KEY_API_BASE_URL] = normalized }
    }

    /** Synchronous initial read of the configured origin (default until set). */
    fun currentApiBaseUrlSync(): String =
        bootstrapPrefs.getString(KEY_BOOTSTRAP_API_BASE_URL, null) ?: Settings.DEFAULT_API_BASE_URL
    suspend fun setDefaultSpeaker(value: Boolean) = context.settingsDataStore.edit { it[KEY_DEFAULT_SPEAKER] = value }
    suspend fun setDiagnosticsEnabled(value: Boolean) = context.settingsDataStore.edit { it[KEY_DIAGNOSTICS] = value }
    suspend fun setOnboarded(value: Boolean) = context.settingsDataStore.edit { it[KEY_ONBOARDED] = value }

    /** Remember the host we are actually attached to (offline mode has no DNS). */
    suspend fun setLocalHost(address: String, port: Int) = context.settingsDataStore.edit {
        it[KEY_LOCAL_HOST] = address
        it[KEY_LOCAL_PORT] = port
    }

    suspend fun clear() {
        bootstrapPrefs.edit().clear().apply()
        context.settingsDataStore.edit { it.clear() }
    }

    private val bootstrapPrefs = context.applicationContext
        .getSharedPreferences("securetalk_bootstrap", Context.MODE_PRIVATE)

    companion object {
        /**
         * Normalizes user-entered server URLs to a clean http(s) origin:
         * trims whitespace, adds https:// when missing, strips /api/v1 and trailing '/' .
         */
        fun normalizeServerUrl(raw: String): String {
            var s = raw.trim().trimEnd('/')
            if (s.isEmpty()) return Settings.DEFAULT_API_BASE_URL.trimEnd('/')
            if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
                s = "https://$s"
            }
            // Never send bearer tokens or metadata in cleartext to a public host:
            // an explicit http:// is only tolerated for loopback/LAN development.
            if (s.startsWith("http://", ignoreCase = true)) {
                val host = s.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
                val local = host == "localhost" || host == "127.0.0.1" || host == "::1" ||
                    host.startsWith("10.") || host.startsWith("192.168.") ||
                    Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(host)
                if (!local) s = "https://" + s.substring("http://".length)
            }
            val apiIdx = s.lowercase().indexOf("/api/v1")
            if (apiIdx > 0) s = s.substring(0, apiIdx)
            return s.trimEnd('/')
        }

        private val KEY_DISPLAY_NAME = stringPreferencesKey("display_name")
        private const val KEY_BOOTSTRAP_API_BASE_URL = "api_base_url"
        val KEY_API_BASE_URL = stringPreferencesKey("api_base_url")
        val KEY_DEFAULT_SPEAKER = booleanPreferencesKey("default_speaker")
        val KEY_DIAGNOSTICS = booleanPreferencesKey("diagnostics_enabled")
        val KEY_ONBOARDED = booleanPreferencesKey("onboarded")
        val KEY_LOCAL_HOST = stringPreferencesKey("local_host_address")
        val KEY_LOCAL_PORT = androidx.datastore.preferences.core.intPreferencesKey("local_host_port")
    }
}
