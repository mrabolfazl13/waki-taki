package com.securetalk.app.di

import android.content.Context
import androidx.core.content.edit
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.securetalk.core.common.di.ApplicationScope
import com.securetalk.core.common.domain.ChannelManager
import com.securetalk.core.common.domain.CommunicationTransport
import com.securetalk.core.common.domain.ConnectionMonitor
import com.securetalk.core.common.domain.GroupKeyManager
import com.securetalk.core.common.domain.ParticipantPresence
import com.securetalk.core.common.domain.PushToTalkController
import com.securetalk.core.common.domain.SecureSessionManager
import com.securetalk.core.common.model.ConnectionState
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.network.api.SecureTalkApi
import com.securetalk.core.network.auth.AuthInterceptor
import com.securetalk.core.network.auth.TokenManager
import com.securetalk.core.network.impl.AuthRepository
import com.securetalk.core.network.impl.ChannelManagerImpl
import com.securetalk.core.network.impl.EnvelopeTransportImpl
import com.securetalk.core.network.impl.LocalChannelManager
import com.securetalk.core.network.impl.PresenceManager
import com.securetalk.core.network.monitor.ConnectionMonitorImpl
import com.securetalk.core.network.nsd.NsdDiscovery
import com.securetalk.core.network.transport.LocalTransport
import com.securetalk.core.network.transport.OnlineTransport
import com.securetalk.core.security.engine.BcCryptoEngine
import com.securetalk.core.security.engine.CryptoEngine
import com.securetalk.core.security.group.ChannelMemberDirectory
import com.securetalk.core.security.group.EnvelopeTransport
import com.securetalk.core.security.group.SenderKeyManager
import com.securetalk.core.security.session.DeviceIdentityManager
import com.securetalk.core.security.session.SecureSessionManagerImpl
import com.securetalk.core.security.store.SecretStore
import com.securetalk.core.security.store.TinkAndroidSecretStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier annotation class OnlineTransportQualifier
@Qualifier annotation class LocalTransportQualifier

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): com.securetalk.core.database.SecureTalkDatabase =
        com.securetalk.core.database.SecureTalkDatabase.get(context)

    @Provides
    @Singleton
    fun channelDao(db: com.securetalk.core.database.SecureTalkDatabase): com.securetalk.core.database.dao.ChannelDao =
        db.channelDao()

    @Provides
    @Singleton
    fun settingsRepository(@ApplicationContext context: Context): com.securetalk.core.database.data.SettingsRepository =
        com.securetalk.core.database.data.SettingsRepository(context)

    @Provides
    @Singleton
    @ApplicationScope
    fun appScope(): CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    // ---- crypto / identity ----------------------------------------------------------------

    @Provides
    @Singleton
    fun cryptoEngine(): CryptoEngine = BcCryptoEngine()

    @Provides
    @Singleton
    fun secretStore(@ApplicationContext context: Context): SecretStore = TinkAndroidSecretStore(context)

    @Provides
    @Singleton
    fun identityManager(engine: CryptoEngine, store: SecretStore): DeviceIdentityManager =
        DeviceIdentityManager(engine, store)

    @Provides
    @Singleton
    fun ownDeviceId(identity: DeviceIdentityManager): OwnDeviceId =
        OwnDeviceId(identity)

    class OwnDeviceId(private val identity: DeviceIdentityManager) {
        val value: String
            get() = identity.ensureIdentity().identity.deviceId.value
    }

    // ---- network ---------------------------------------------------------------------------

    /** Tokens survive process restarts (the join flow 401 bug after relaunch). */
    @Provides
    @Singleton
    fun tokenStore(@ApplicationContext context: Context): com.securetalk.core.network.auth.TokenStore {
        val prefs = context.getSharedPreferences("securetalk_tokens", Context.MODE_PRIVATE)
        return object : com.securetalk.core.network.auth.TokenStore {
            override fun save(access: String?, refresh: String?) {
                prefs.edit()
                    .putString("access", access)
                    .putString("refresh", refresh)
                    .apply()
            }

            override fun load(): Pair<String, String>? {
                val access = prefs.getString("access", null)
                val refresh = prefs.getString("refresh", null)
                return if (access != null && refresh != null) access to refresh else null
            }

            override fun saveSession(session: com.securetalk.core.network.auth.PersistedSession?) {
                prefs.edit {
                    if (session == null) {
                        remove("session_user_id").remove("session_device_id").remove("session_display_name")
                    } else {
                        putString("session_user_id", session.userId)
                        putString("session_device_id", session.deviceId)
                        putString("session_display_name", session.displayName)
                    }
                }
            }

            override fun loadSession(): com.securetalk.core.network.auth.PersistedSession? {
                val userId = prefs.getString("session_user_id", null)
                val displayName = prefs.getString("session_display_name", null)
                return if (userId != null && displayName != null) {
                    com.securetalk.core.network.auth.PersistedSession(
                        userId,
                        prefs.getString("session_device_id", "") ?: "",
                        displayName,
                    )
                } else null
            }
        }
    }

    @Provides
    @Singleton
    fun tokenManager(store: com.securetalk.core.network.auth.TokenStore): TokenManager = TokenManager(store)

    @Provides
    @Singleton
    fun baseUrl(
        settingsRepository: com.securetalk.core.database.data.SettingsRepository,
        @ApplicationScope scope: CoroutineScope,
    ): BaseUrl {
        // No runBlocking on app start (T3-5): read the mirror SharedPreferences
        // synchronously, then keep it in sync from DataStore for runtime changes.
        val base = BaseUrl(normalizeApiOrigin(settingsRepository.currentApiBaseUrlSync()))
        scope.launch {
            settingsRepository.settings
                .map { it.apiBaseUrl }
                .distinctUntilChanged()
                .collect { base.value = normalizeApiOrigin(it) }
        }
        return base
    }

    /** Accept both legacy ".../api/v1" values and plain origins; always end in '/'. */
    private fun normalizeApiOrigin(url: String): String {
        val trimmed = url.trim()
        val origin = trimmed.substringBefore("/api/v1").trimEnd('/')
        return if (origin.startsWith("http://") || origin.startsWith("https://")) "$origin/" else "https://wakitaki.sadsirco.ir/"
    }

    class BaseUrl(url: String) {
        @Volatile var value: String = url
    }

    @Provides
    @Singleton
    fun restApi(baseUrl: BaseUrl, tokens: TokenManager): SecureTalkApi {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        // BaseUrl now holds the server origin; the versioned REST prefix is placed here.
        val restBaseUrl = baseUrl.value.trimEnd('/') + "/api/v1/"
        // Runtime server URL changes (settings) rewrite only scheme/host/port of
        // every REST request, so no restart and no Retrofit rebuild is needed.
        val dynamicHost = okhttp3.Interceptor { chain ->
            val request = chain.request()
            val target = normalizeApiOrigin(baseUrl.value).toHttpUrl()
            val rewritten = request.url.newBuilder()
                .scheme(target.scheme)
                .host(target.host)
                .port(target.port)
                .build()
            chain.proceed(request.newBuilder().url(rewritten).build())
        }
        // Retrofit uses its own client with auth headers; token refresh reuses a bare client
        // to avoid a circular construction between Retrofit and OkHttpClient.
        // The authenticator resolves the api lazily (set right after retrofit.create)
        // so 401s trigger the refresh flow and a retry (ARCHITECTURE §5 rotation).
        val apiRef = java.util.concurrent.atomic.AtomicReference<SecureTalkApi?>(null)
        val baseClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(AuthInterceptor(tokens))
            .addInterceptor(dynamicHost)
            .authenticator(
                com.securetalk.core.network.auth.TokenAuthenticator(tokens) { refresh ->
                    val api = apiRef.get()
                    if (api == null) {
                        com.securetalk.core.network.auth.RefreshOutcome.Transient
                    } else {
                        kotlinx.coroutines.runBlocking {
                            runCatching { api.refresh(com.securetalk.core.network.api.RefreshRequest(refresh)) }
                                .fold(
                                    onSuccess = {
                                        com.securetalk.core.network.auth.RefreshOutcome.Success(
                                            it.access_token,
                                            it.refresh_token,
                                        )
                                    },
                                    onFailure = { error ->
                                        // 401/403 means the session is revoked; anything else
                                        // (no internet) must keep the user signed in offline.
                                        val http = (error as? retrofit2.HttpException)
                                            ?: (error.cause as? retrofit2.HttpException)
                                        if (http?.code() == 401 || http?.code() == 403) {
                                            com.securetalk.core.network.auth.RefreshOutcome.Rejected
                                        } else {
                                            com.securetalk.core.network.auth.RefreshOutcome.Transient
                                        }
                                    },
                                )
                        }
                    }
                },
            )
            .build()
        val retrofit = Retrofit.Builder()
            .baseUrl(restBaseUrl)
            .client(baseClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
        val api = retrofit.create(SecureTalkApi::class.java)
        apiRef.set(api)
        // Keep baseUrl switchable: dynamicHost rewrites the origin per request,
        // and OnlineTransport reads the provider on every connect/reconnect.
        return api
    }

    @Provides
    @Singleton
    fun wsClient(tokens: TokenManager): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .addInterceptor(AuthInterceptor(tokens))
        .build()

    @Provides
    @Singleton
    @OnlineTransportQualifier
    fun onlineTransport(
        wsClient: OkHttpClient,
        @ApplicationScope scope: CoroutineScope,
        tokens: TokenManager,
        api: SecureTalkApi,
        baseUrl: BaseUrl,
        own: OwnDeviceId,
    ): OnlineTransport = OnlineTransport(wsClient, scope, api, tokens, { baseUrl.value }, own.value)

    @Provides
    @Singleton
    @LocalTransportQualifier
    fun localTransport(
        wsClient: OkHttpClient,
        @ApplicationScope scope: CoroutineScope,
        tokens: TokenManager,
        own: OwnDeviceId,
    ): LocalTransport = LocalTransport(wsClient, scope, tokens, deviceId = own.value)

    /**
     * Mode-aware transport: merges both underlying transports' event streams and
     * routes calls to whichever mode is active. Mode is switched explicitly via
     * ConnectionMonitor.confirmSwitchToLocal/Online (never silently — §8).
     */
    @Provides
    @Singleton
    fun communicationTransport(
        @ApplicationScope scope: CoroutineScope,
        @OnlineTransportQualifier online: OnlineTransport,
        @LocalTransportQualifier local: LocalTransport,
        monitor: Provider<ConnectionMonitor>,
    ): CommunicationTransport {
        val merged = MutableSharedFlow<WsEvent>(replay = 0, extraBufferCapacity = 256)
        online.events.onEach { merged.emit(it) }.launchIn(scope)
        local.events.onEach { merged.emit(it) }.launchIn(scope)
        // Real transport state: previously this was a constant DISCONNECTED flow, so the
        // UI badge and the actual socket disagreed (PTT failed with "Transport
        // unavailable" while the screen claimed to be connected, or vice versa).
        val mergedState = MutableStateFlow(com.securetalk.core.common.model.TransportState.DISCONNECTED)
        // Mirror the transport that is ACTIVE AT EMISSION TIME, read from its current
        // value. The old code latched whichever flow emitted while the mode guard
        // happened to hold, so after an explicit mode switch the merged state could
        // stay DISCONNECTED (or CONNECTED) while the real socket said otherwise —
        // the UI badge lied and, worse, code that inspected `state` bailed out.
        fun syncState() {
            mergedState.value = if (monitor.get().linkMode.value == com.securetalk.core.common.domain.LinkMode.LOCAL) local.state.value else online.state.value
        }
        online.state.onEach { syncState() }.launchIn(scope)
        local.state.onEach { syncState() }.launchIn(scope)
        return object : CommunicationTransport {
            override val events: MutableSharedFlow<WsEvent> = merged
            override val state: StateFlow<com.securetalk.core.common.model.TransportState> = mergedState

            private val active: CommunicationTransport get() = if (monitor.get().linkMode.value == com.securetalk.core.common.domain.LinkMode.LOCAL) local else online

            override suspend fun connect(): Result<Unit> = active.connect()
            override suspend fun disconnect() {
                online.disconnect()
                local.disconnect()
            }
            override suspend fun send(command: com.securetalk.core.common.protocol.WsCommand) = active.send(command)
            override suspend fun sendMedia(packet: com.securetalk.core.common.model.MediaPacket) =
                active.sendMedia(packet)
            override suspend fun sendKeyEnvelope(envelope: com.securetalk.core.common.model.KeyEnvelope) =
                active.sendKeyEnvelope(envelope)
            override suspend fun setActiveChannel(channelId: com.securetalk.core.common.model.ChannelId?) {
                online.setActiveChannel(channelId)
                local.setActiveChannel(channelId)
            }

            override fun setJoinIdentity(displayName: String, channelName: String) {
                local.setDisplayName(displayName)
                local.setPendingChannelName(channelName)
            }
        }
    }

    @Provides
    @Singleton
    fun authRepository(api: SecureTalkApi, tokens: TokenManager, identity: DeviceIdentityManager): AuthRepository =
        AuthRepository(api, tokens, identity)

    @Provides
    @Singleton
    fun secureSessionManager(
        engine: CryptoEngine,
        identity: DeviceIdentityManager,
        auth: AuthRepository,
        store: SecretStore,
        @LocalTransportQualifier localTransport: LocalTransport,
        monitor: Provider<ConnectionMonitor>,
    ): SecureSessionManager {
        // OFFLINE the REST key directory cannot answer (no internet), so pairwise
        // sessions were never created, no sender key was distributed and every
        // media packet failed to decrypt — total silence with a green "connected".
        // Route bundle lookups through the local host relay in local mode.
        //
        // IMPORTANT: this uses the LOCAL transport directly, not the mode-merging
        // wrapper. The wrapper's merged state flag could still read DISCONNECTED
        // long after the offline socket was up (it only updated while the mode
        // guard held), so every lookup aborted with "local transport not
        // connected" while the session log showed CONNECTED — the exact reason
        // `distribute: built 0/1 envelopes` appeared on every single press.
        // (Constructed inline: the class is not @Inject-annotated.)
        val localBundles = com.securetalk.core.network.impl.LocalPreKeyBundleDirectory(localTransport)
        val directory = object : com.securetalk.core.security.session.PreKeyBundleDirectory {
            override suspend fun bundleFor(deviceId: com.securetalk.core.common.model.DeviceId): Result<com.securetalk.core.common.model.PreKeyBundleData?> =
                if (monitor.get().linkMode.value == com.securetalk.core.common.domain.LinkMode.LOCAL) localBundles.bundleFor(deviceId) else auth.bundleFor(deviceId)
        }
        // Persistent TOFU pins in the Keystore-sealed store: a malicious relay or
        // server that swaps a peer's prekey bundle is detected across restarts.
        return SecureSessionManagerImpl(
            engine,
            identity,
            directory,
            com.securetalk.core.security.session.SecretStorePeerPinStore(store),
        )
    }

    @Provides
    @Singleton
    fun nsdDiscovery(@ApplicationContext context: Context): NsdDiscovery = NsdDiscovery(context)

    @Provides
    @Singleton
    fun localHostServer(
        @ApplicationScope scope: CoroutineScope,
        own: OwnDeviceId,
    ): com.securetalk.core.network.localhost.LocalHostServer =
        com.securetalk.core.network.localhost.LocalHostServer(
            scope = scope,
            ownDeviceId = own.value,
            ownDisplayName = "میزبان",
        )

    @Provides
    @Singleton
    fun connectionMonitor(
        @ApplicationContext context: Context,
        @OnlineTransportQualifier online: OnlineTransport,
        @LocalTransportQualifier local: LocalTransport,
        sessions: SecureSessionManager,
        nsd: NsdDiscovery,
        settings: com.securetalk.core.database.data.SettingsRepository,
        @ApplicationScope scope: CoroutineScope,
    ): ConnectionMonitor = ConnectionMonitorImpl(context, online, local, sessions, nsd, settings, scope)

    // ---- audio -----------------------------------------------------------------------------

    @Provides
    @Singleton
    fun audioEngine(
        @ApplicationContext context: Context,
        @ApplicationScope scope: CoroutineScope,
    ): com.securetalk.core.common.domain.AudioEngine =
        com.securetalk.core.audio.AndroidAudioEngine(context, scope).also { it.start() }

    // ---- channel layer ----------------------------------------------------------------------

    @Provides
    @Singleton
    fun onlineChannelManager(
        api: SecureTalkApi,
        db: com.securetalk.core.database.SecureTalkDatabase,
        identity: DeviceIdentityManager,
        auth: AuthRepository,
    ): ChannelManagerImpl = ChannelManagerImpl(
        api,
        db.channelDao(),
        db.memberDao(),
        // The backend compares owner_id to the authenticated user id; using ""
        // would mark every channel as not owned. AuthRepository holds the id.
        ownUserId = { auth.session.value.userId },
        isLocalMode = { false },
        auth = auth,
    )

    @Provides
    @Singleton
    fun localChannelManager(
        db: com.securetalk.core.database.SecureTalkDatabase,
        identity: DeviceIdentityManager,
        localHostServer: com.securetalk.core.network.localhost.LocalHostServer,
    ): LocalChannelManager = LocalChannelManager(
        db.channelDao(),
        db.memberDao(),
        ownUserId = { identity.ensureIdentity().identity.deviceId.value },
        ownDisplayName = { "local-user" },
        ownDeviceId = { identity.ensureIdentity().identity.deviceId.value },
        hostEndpoint = { localHostServer.localEndpoint() },
    )

    @Provides
    @Singleton
    fun channelManager(
        online: ChannelManagerImpl,
        local: LocalChannelManager,
        monitor: Provider<ConnectionMonitor>,
    ): ChannelManager = object : ChannelManager {
        private val active: ChannelManager get() = if (monitor.get().linkMode.value == com.securetalk.core.common.domain.LinkMode.LOCAL) local else online
        override val channels = kotlinx.coroutines.flow.merge(online.channels, local.channels)
        override suspend fun refresh() = active.refresh()
        override suspend fun createChannel(name: String) = active.createChannel(name)
        override suspend fun joinChannel(inviteCode: String) = active.joinChannel(inviteCode)
        override suspend fun leaveChannel(id: com.securetalk.core.common.model.ChannelId) = active.leaveChannel(id)
        override suspend fun deleteChannel(id: com.securetalk.core.common.model.ChannelId) = active.deleteChannel(id)
        override suspend fun createInvite(id: com.securetalk.core.common.model.ChannelId) = active.createInvite(id)
        override suspend fun validateInvite(code: String) = active.validateInvite(code)
        override suspend fun setChannelEnabled(id: com.securetalk.core.common.model.ChannelId, enabled: Boolean) =
            active.setChannelEnabled(id, enabled)
        override suspend fun members(id: com.securetalk.core.common.model.ChannelId) = active.members(id)
        override suspend fun removeMember(id: com.securetalk.core.common.model.ChannelId, userId: com.securetalk.core.common.model.DeviceId) =
            active.removeMember(id, userId)
        override suspend fun rotateEpoch(id: com.securetalk.core.common.model.ChannelId) =
            active.rotateEpoch(id)
    }

    @Provides
    @Singleton
    fun memberDirectory(channelManager: ChannelManager): ChannelMemberDirectory =
        object : ChannelMemberDirectory {
            override suspend fun memberDevices(channelId: com.securetalk.core.common.model.ChannelId): List<com.securetalk.core.common.model.DeviceId> =
                channelManager.members(channelId)
                    .getOrDefault(emptyList())
                    .map { it.deviceId }
        }

    @Provides
    @Singleton
    fun envelopeTransport(
        api: SecureTalkApi,
        transport: CommunicationTransport,
        monitor: Provider<ConnectionMonitor>,
        own: OwnDeviceId,
    ): EnvelopeTransport = EnvelopeTransportImpl(
        api,
        transport,
        isOnlineMode = { monitor.get().linkMode.value != com.securetalk.core.common.domain.LinkMode.LOCAL },
        ownDeviceId = { own.value },
    )

    @Provides
    @Singleton
    fun groupKeyManager(
        engine: CryptoEngine,
        sessions: SecureSessionManager,
        identity: DeviceIdentityManager,
        envelopeTransport: EnvelopeTransport,
        directory: ChannelMemberDirectory,
    ): GroupKeyManager = SenderKeyManager(engine, sessions, identity, envelopeTransport, directory)

    @Provides
    @Singleton
    fun presence(
        transport: CommunicationTransport,
        channelManager: ChannelManager,
        @ApplicationScope scope: CoroutineScope,
    ): ParticipantPresence = PresenceManager(
        memberSource = { channelId -> channelManager.members(channelId).getOrDefault(emptyList()) },
        transport = transport,
        scope = scope,
    )

    @Provides
    @Singleton
    fun pushToTalkController(
        transport: CommunicationTransport,
        audio: com.securetalk.core.common.domain.AudioEngine,
        keys: GroupKeyManager,
        own: OwnDeviceId,
        @ApplicationScope scope: CoroutineScope,
    ): PushToTalkController = com.securetalk.core.common.domain.DefaultPushToTalkController(
        transport,
        audio,
        keys,
        com.securetalk.core.common.model.DeviceId(own.value),
        scope = scope,
    )
}
