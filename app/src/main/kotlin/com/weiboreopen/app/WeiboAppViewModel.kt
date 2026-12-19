package com.weiboreopen.app

import android.app.Application
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.util.Log
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import com.weiboreopen.app.design.WeiboPalette
import com.weiboreopen.core.AccountSummary
import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.DESKTOP_USER_AGENT
import com.weiboreopen.core.Emoji
import com.weiboreopen.core.ProbeResult
import com.weiboreopen.core.ProbeRunner
import com.weiboreopen.core.ProbeState
import com.weiboreopen.core.ReadProbeReport
import com.weiboreopen.core.ReaderPreferences
import com.weiboreopen.core.ReaderPreferencesStore
import com.weiboreopen.core.RichText
import com.weiboreopen.core.Session
import com.weiboreopen.core.SessionStore
import com.weiboreopen.core.SingleExoPlayerManager
import com.weiboreopen.core.Status
import com.weiboreopen.core.TextSpan
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.accountDatabaseName
import com.weiboreopen.core.engine.MediaStoreSaver
import com.weiboreopen.core.weiboImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.UUID

internal data class FeedPost(
    val post: Status,
    val spans: List<TextSpan>,
    val repostSpans: List<TextSpan>,
)

internal enum class Appearance(
    val title: String,
) {
    System("跟随系统"),
    Light("浅色"),
    Dark("深色"),
}

internal data class M0State(
    val online: Boolean,
    val hasFixtures: Boolean,
    val loggedIn: Boolean = false,
    val busy: Boolean = false,
    val readResults: List<ProbeResult> = emptyList(),
    val writeResults: List<ProbeResult> = emptyList(),
    val posts: List<FeedPost> = emptyList(),
    val videos: List<String> = emptyList(),
    val captureCount: Int = 0,
    val message: String? = null,
    val appearance: Appearance = Appearance.System,
    val palette: WeiboPalette = WeiboPalette.Blue,
    val ready: Boolean = false,
    val accounts: List<AccountSummary> = emptyList(),
) {
    fun resetProbes(keepPostsAndCount: Boolean = false): M0State =
        copy(
            readResults = emptyList(),
            writeResults = emptyList(),
            videos = emptyList(),
            posts = if (keepPostsAndCount) posts else emptyList(),
            captureCount = if (keepPostsAndCount) captureCount else 0,
        )
}

internal class AppSource(
    val api: WeiboAjaxClient,
    val database: WeiboDatabase,
    val repository: WeiboRepository,
    parentScope: CoroutineScope,
    val accountScope: String = "weibo-online",
    val messageReadScope: String = accountScope,
    initialUid: String? = null,
    onReleaseAttachments: (removedUris: List<String>, remainingUris: Set<String>) -> Unit = { _, _ -> },
) {
    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    val scope = CoroutineScope(parentScope.coroutineContext + job)
    val editor = DraftEditor(scope, repository, onReleaseAttachments)
    val messageMutations = MessageMutationCoordinator()
    var ownUid by mutableStateOf(initialUid)
        private set

    fun syncVerifiedProfile(
        store: SessionStore,
        accountId: String,
        uid: String,
        displayName: String,
        avatarUrl: String?,
        onUpdated: (List<AccountSummary>) -> Unit,
    ) {
        val uidConflict = ownUid != null && ownUid != uid
        if (!job.isActive || uid.isBlank() || uidConflict) return
        ownUid = uid
        if (displayName.isBlank()) return
        scope.launch {
            if (store.updateAccountProfile(accountId, uid, displayName, avatarUrl, preserveConfirmedUid = true)) {
                onUpdated(store.listAccounts())
            }
        }
    }

    suspend fun <T> request(operation: suspend () -> T): T {
        val task = scope.async { operation() }
        try {
            return task.await()
        } finally {
            task.cancel()
        }
    }

    fun retire(): Job {
        scope.cancel()
        ownUid = null
        editor.close(persistDraft = false)
        return job
    }
}

internal class EmojiCatalog(
    val source: AppSource,
    val entries: Map<String, Emoji>,
)

@Suppress("TooManyFunctions") // Root ViewModel coordinates session vault, preferences, share intake, and probes.
internal class WeiboAppViewModel(
    private val app: Application,
    private val beforeAccountCleanup: (String) -> Unit = {},
    private val shareQueueFactory: ((CoroutineScope) -> PendingShareQueue)? = null,
    private val onlineClientFactory: (Session?, ApiResult.SessionChallenge?) -> WeiboAjaxClient = ::createOnlineClient,
    sessionStoreFactory: () -> SessionStore,
) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, sessionStoreFactory = { SessionStore(app) })

    private var local: LocalFixtures? = null
    internal val fixtureOrigin: String? get() = local?.origin
    private val normalSessionStore by lazy(sessionStoreFactory)
    private var fixtureSessionStore: SessionStore? = null
    private val sessionStore get() = fixtureSessionStore ?: normalSessionStore
    private val readerPreferencesStore by lazy {
        ReaderPreferencesStore(app, startupTrial.preferenceName("reader_preferences"))
    }
    private var isolatedLoopback = false
    private var fixtureMessageReadId: String? = null
    private var fixtureStorageScope: String? = null
    private var fixtureAccountTrial = false
    val startupTrial = StartupTrialScope()
    val startupRefresh = StartupRefresh<AppSource>()
    val isFixtureAccountTrial: Boolean get() = fixtureAccountTrial
    var imageCacheObservation = false
        private set
    private val loopbackDatabase = lazy { openLoopbackDatabase(app, isolatedLoopback, fixtureStorageScope) }
    private val loopbackDb by loopbackDatabase
    private val onlineDatabases = OnlineDatabases(app)

    @Volatile private var session: Session? = null

    @Volatile private var recoveryIsolationPending = false
    private var activeAccountId: String? = null
    private val accountChallenges = AccountChallengeRegistry()
    private var sessionRead: Job? = null
    private var operationJob: Job? = null
    private var sessionTransition: Deferred<Boolean>? = null
    private var report: ReadProbeReport? = null
    private var onlineSource: AppSource? = null
    private val loopbackSource by lazy { createSource(requireNotNull(local).origin) }
    private val preferences by lazy { app.getSharedPreferences(startupTrial.preferenceName("appearance"), 0) }
    private val mutable = MutableStateFlow(M0State(online = true, hasFixtures = false))
    val state = mutable.asStateFlow()
    val readerPreferences: StateFlow<ReaderPreferences> get() = readerPreferencesStore.preferences
    private val shareQueue by lazy {
        shareQueueFactory?.let { return@lazy it(viewModelScope) }
        if (fixtureAccountTrial || startupTrial.active) {
            val path = File(app.noBackupFilesDir, "${requireNotNull(fixtureStorageScope)}/shares.json")
            PendingShareQueue(app, viewModelScope, path, File(requireNotNull(path.parentFile), "pending"))
        } else {
            PendingShareQueue(app, viewModelScope)
        }
    }
    private val removalJournal by lazy {
        AccountRemovalCoordinator(
            app,
            sessionStore,
            shareQueue,
            fixtureStorageScope.takeIf { fixtureAccountTrial },
            detach = { id ->
                beforeAccountCleanup(id)
                if (accountDatabaseName(id) == onlineDatabases.activeName) closeAndDetachOnlineDatabase()
            },
            clearChallenge = { accountChallenges.clearAccount(it) },
            clearWeb = { awaitWebLoginCleanup(context = app) },
        )
    }
    val pendingShares: StateFlow<List<PendingShare>> get() = shareQueue.shares
    private val mutableSource = MutableStateFlow<AppSource?>(null)
    val source = mutableSource.asStateFlow()
    private val mutableEmojis = MutableStateFlow<EmojiCatalog?>(null)
    val emojis: StateFlow<EmojiCatalog?> = mutableEmojis.asStateFlow()
    lateinit var images: coil3.ImageLoader
        private set
    lateinit var player: SingleExoPlayerManager
        private set

    init {
        viewModelScope.launch {
            source.collectLatest { active ->
                mutableEmojis.value = null
                if (active == null) return@collectLatest
                active.repository.observeEmojis().collect { entries ->
                    if (mutableEmojis.value?.entries != entries) mutableEmojis.value = EmojiCatalog(active, entries)
                }
            }
        }
    }

    fun receiveShareIntent(intent: Intent?) {
        if (fixtureAccountTrial || startupTrial.active) return
        shareQueue.enqueue(intent, currentAccountScope())
    }

    suspend fun claimPendingShare(
        shareId: String,
        accountScope: String,
    ): ClaimedShare? = shareQueue.claimShare(shareId, accountScope)

    fun consumePendingShare(id: String) {
        shareQueue.consume(id)
    }

    private fun currentAccountScope(): String? =
        source.value?.accountScope?.takeIf {
            !recoveryIsolationPending && state.value.ready && (state.value.loggedIn || !state.value.online)
        }

    fun updateReaderPreferences(transform: (ReaderPreferences) -> ReaderPreferences) {
        readerPreferencesStore.update(transform)
    }

    fun initialize(
        forceLoopback: Boolean,
        isolatedLoopback: Boolean = false,
        fixtureOptions: FixtureReadOptions = FixtureReadOptions(),
        startupEntry: Boolean = false,
    ) {
        if (state.value.ready || state.value.busy) return
        this.isolatedLoopback = BuildConfig.DEBUG && forceLoopback && isolatedLoopback
        fixtureMessageReadId = fixtureOptions.messageReadId.takeIf { this.isolatedLoopback }
        fixtureStorageScope = fixtureOptions.storageScope(this.isolatedLoopback)
        fixtureAccountTrial = this.isolatedLoopback && fixtureStorageScope != null && fixtureOptions.accountTrial
        startupTrial.configure(fixtureOptions, fixtureStorageScope)
        imageCacheObservation = fixtureStorageScope != null && fixtureOptions.readFailure == "image-cache-observation"
        runOperation {
            withContext(Dispatchers.IO) { readerPreferencesStore.hydrate() }
            val deferSession = initializeSource(forceLoopback, fixtureOptions.takeIf { this.isolatedLoopback })
            player = SingleExoPlayerManager(app, local?.origin) { session?.userAgent ?: DESKTOP_USER_AGENT }
            observePlayer(viewModelScope, player)
            if (!fixtureAccountTrial && !startupTrial.active) removeLegacyWebData(app, preferences)
            val refreshEnabled =
                startupEntry && state.value.canReadTimeline && readerPreferences.value.feedReading.refreshOnStartup
            startupRefresh.arm(requireNotNull(source.value), refreshEnabled)
            mutable.update { it.copy(ready = true) }
            logFixtureReady(deferSession || fixtureAccountTrial)
            startDeferredSessionRead(deferSession)
        }
    }

    private fun startDeferredSessionRead(deferSession: Boolean) {
        if (!deferSession || isolatedLoopback) return
        recoveryIsolationPending = true
        sessionRead =
            viewModelScope.launch {
                val snapshot =
                    runCatching {
                        removalJournal.recover()
                        sessionStore.readSnapshotForStartup()
                    }.getOrNull() ?: return@launch
                session = snapshot.activeSession
                activeAccountId = snapshot.activeAccountId
                val readyToBind = isolateRecoveredShares(sessionStore, shareQueue, snapshot.recoveredFromCorruption)
                recoveryIsolationPending = !readyToBind
                if (readyToBind) {
                    val scope =
                        source.value?.accountScope?.takeIf {
                            snapshot.activeSession?.loggedIn == true || !state.value.online
                        }
                    shareQueue.restoreAndBind(accountScope = scope)
                }
                mutable.update {
                    it.copy(loggedIn = snapshot.activeSession?.loggedIn == true, accounts = snapshot.accounts)
                }
            }
    }

    private suspend fun initializeSource(
        forceLoopback: Boolean,
        fixtureOptions: FixtureReadOptions?,
    ): Boolean =
        withContext(Dispatchers.IO) {
            if (fixtureAccountTrial) {
                fixtureSessionStore = prepareFixtureAccounts(app, requireNotNull(fixtureStorageScope))
            }
            if (local == null) local = app.assets.configuredLocalFixtures(fixtureOptions)
            val hasFixtures = local != null
            check(!(fixtureAccountTrial || startupTrial.active) || hasFixtures)
            val deferSession = forceLoopback && hasFixtures && !fixtureAccountTrial
            var accounts = emptyList<AccountSummary>()
            var recoveredCorruptVault = false
            if (!deferSession) {
                removalJournal.recover()
                val snapshot = sessionStore.readSnapshotForStartup()
                session = snapshot.activeSession
                accounts = snapshot.accounts
                activeAccountId = snapshot.activeAccountId
                recoveredCorruptVault = snapshot.recoveredFromCorruption
            }
            val loggedIn = session?.loggedIn == true
            val online = !hasFixtures || (loggedIn && !forceLoopback)
            images =
                weiboImageLoader(
                    app,
                    local?.origin,
                    fixtureOptions?.readingNeighborTrial,
                    local?.imageEventListener,
                ) {
                    session?.userAgent ?: DESKTOP_USER_AGENT
                }
            val initialState = initialAppState(online, hasFixtures, loggedIn, accounts, preferences)
            val initialSource = sourceFor(online, accounts)
            if (!deferSession) {
                val readyToBind = isolateRecoveredShares(sessionStore, shareQueue, recoveredCorruptVault)
                recoveryIsolationPending = !readyToBind
                if (readyToBind) {
                    shareQueue.restoreAndBind(accountScope = initialSource.accountScope.takeIf { loggedIn || !online })
                }
            }
            mutableSource.value = initialSource
            mutable.value = initialState
            deferSession
        }

    private fun closeAndDetachOnlineDatabase() {
        if (state.value.online) mutableSource.value = null
        onlineDatabases.detach()
    }

    private fun sourceFor(
        online: Boolean,
        accounts: List<AccountSummary>,
    ): AppSource {
        if (!online && !fixtureAccountTrial) return loopbackSource
        return onlineSource ?: run {
            val origin = if (fixtureAccountTrial) requireNotNull(local).origin else null
            val uid = accounts.firstOrNull { it.id == activeAccountId }?.uid
            val verifiedUid = uid?.takeIf { session?.loggedIn == true && it.isNotBlank() }
            createSource(origin, verifiedUid).also { source ->
                onlineSource = source
                // retire().join() must finish this collector before reauthentication clears the challenge.
                if (origin == null) {
                    source.scope.launch {
                        source.api.sessionChallenge.collect { challenge ->
                            if (challenge != null) accountChallenges.recordScope(source.accountScope, challenge)
                        }
                    }
                }
            }
        }
    }

    private suspend fun resetOnlineSource(
        accounts: List<AccountSummary>,
        online: Boolean = state.value.online,
    ) {
        onlineSource = null
        if (online || fixtureAccountTrial) {
            val next = withContext(Dispatchers.IO) { sourceFor(online = true, accounts) }
            mutableSource.value = next
        }
        withContext(Dispatchers.IO) { onlineDatabases.closeRetired() }
    }

    private fun createSource(
        origin: String? = null,
        uid: String? = null,
    ): AppSource {
        val database =
            if (origin == null || fixtureAccountTrial) {
                val accountId = activeAccountId ?: fixtureStorageScope.takeIf { fixtureAccountTrial }
                onlineDatabases.open(accountDatabaseName(accountId))
            } else {
                loopbackDb
            }
        val scopeKey =
            if (fixtureAccountTrial) {
                requireNotNull(onlineDatabases.activeName).removeSuffix(".db")
            } else {
                sourceScopeKey(origin, activeAccountId, isolatedLoopback, fixtureStorageScope)
            }
        val api =
            origin?.let { WeiboAjaxClient(it, allowLoopback = true) }
                ?: onlineClientFactory(session, accountChallenges.activeFor(activeAccountId))
        val saver = configuredMediaSaver(app, session?.userAgent ?: DESKTOP_USER_AGENT, origin, readerPreferences)
        return AppSource(
            api = api,
            database = database,
            repository = WeiboRepository(api, database, WeiboPayloads(origin), saver),
            parentScope = viewModelScope,
            accountScope = scopeKey,
            messageReadScope = messageReadScopeFor(scopeKey, fixtureMessageReadId),
            initialUid = if (origin != null && !fixtureAccountTrial) FIXTURE_PROFILE_UID else uid,
        ) { removed, remaining -> releaseUnusedAccountDraftFiles(app, scopeKey, removed, remaining) }
    }

    fun setSource(online: Boolean) {
        if (fixtureStorageScope != null && online) return
        val available = online || local != null
        if (!state.value.ready || state.value.online == online || !available) return
        startupRefresh.cancel()
        runOperation {
            if (online) {
                sessionRead?.join()
                val readyToBind = isolateRecoveredShares(sessionStore, shareQueue, recovered = false)
                recoveryIsolationPending = !readyToBind
            }
            val nextSource = withContext(Dispatchers.IO) { sourceFor(online, state.value.accounts) }
            val nextScope = nextSource.accountScope.takeIf { state.value.loggedIn || !online }
            if (!recoveryIsolationPending) shareQueue.setActiveAccountScope(nextScope)
            report = null
            VideoSessions.closeFor(this)
            player.stop()
            mutableSource.value?.editor?.close()
            mutableSource.value = nextSource
            mutable.update {
                M0State(
                    online = online,
                    hasFixtures = it.hasFixtures,
                    loggedIn = it.loggedIn,
                    busy = true,
                    appearance = it.appearance,
                    palette = it.palette,
                    ready = true,
                    accounts = it.accounts,
                )
            }
        }
    }

    fun setAppearance(appearance: Appearance) {
        mutable.update { it.copy(appearance = appearance) }
        viewModelScope.launch(Dispatchers.IO) { preferences.edit().putString("mode", appearance.name).apply() }
    }

    fun setPalette(palette: WeiboPalette) {
        mutable.update { it.copy(palette = palette) }
        preferences.edit().putString("palette", palette.name).apply()
    }

    suspend fun saveSession(
        newSession: Session,
        addNewAccount: Boolean = false,
    ): Boolean {
        val promoteOnline = !isolatedLoopback && fixtureStorageScope == null && !fixtureAccountTrial
        return runAccountTransition(promoteOnlineOnSuccess = promoteOnline) {
            if (fixtureAccountTrial) return@runAccountTransition false
            val prior = session
            val accounts = sessionStore.listAccountsForLogin()
            val shouldProbeOnline = state.value.online || promoteOnline
            val probe = resolveSessionUid(newSession, shouldProbeOnline, onlineClientFactory)
            if (probe is UidProbeResult.Challenged) {
                val owners = sessionStore.challengeOwners(accounts, probe.resolvedUid, prior, newSession, addNewAccount)
                owners.forEach { accountChallenges.record(it.id, probe.challenge) }
                mutable.update { it.copy(message = "需要完成风控验证，请在登录页继续验证") }
                return@runAccountTransition false
            }
            val resolved = probe as? UidProbeResult.Resolved
            session = null
            val savedId =
                persistIncomingAccount(
                    sessionStore = sessionStore,
                    newSession = newSession,
                    addNewAccount = addNewAccount,
                    storedAccounts = accounts,
                    resolvedUid = resolved?.uid,
                    previousLogin = prior?.loginCookie(),
                    incomingLogin = newSession.loginCookie(),
                    resolvedDisplayName = resolved?.displayName,
                    resolvedAvatarUrl = resolved?.avatarUrl,
                )
            if (!shouldProbeOnline || resolved != null) accountChallenges.clearAccount(savedId)
            true
        }?.await() == true
    }

    fun signOut() {
        runAccountTransition {
            removalJournal.signOut()
            mutable.update { it.copy(message = "已退出所有账号") }
            true
        }
    }

    fun switchAccount(accountId: String) {
        if (accountId == activeAccountId) return
        runAccountTransition {
            sessionStore.switchAccount(accountId) != null
        }
    }

    fun removeAccount(accountId: String) {
        runAccountTransition {
            removalJournal.removeAccount(accountId)
            mutable.update { it.copy(message = "已移除账号") }
            true
        }
    }

    fun syncActiveAccountProfile(
        profileSource: AppSource,
        uid: String,
        displayName: String,
        avatarUrl: String?,
    ) {
        val currentId = activeAccountId ?: return
        val current = state.value
        val validSession = profileSource === source.value && current.online && current.loggedIn
        val normalizedUid = uid.trim()
        val validUid = normalizedUid.isNotEmpty() && current.accounts.canSyncProfile(currentId, normalizedUid)
        if (!validSession || !validUid) return
        profileSource.syncVerifiedProfile(sessionStore, currentId, normalizedUid, displayName, avatarUrl) { refreshed ->
            if (profileSource === source.value && state.value.loggedIn) {
                mutable.update { it.copy(accounts = refreshed) }
            }
        }
    }

    private fun runAccountTransition(
        promoteOnlineOnSuccess: Boolean = false,
        operation: suspend () -> Boolean,
    ): Deferred<Boolean>? {
        if (startupTrial.active || !state.value.ready || sessionTransition?.isActive == true) return null
        startupRefresh.cancel()
        val online = state.value.online
        onlineSource?.let { current ->
            current.api.sessionChallenge.value
                ?.let { accountChallenges.recordScope(current.accountScope, it) }
        }
        val previousWork = operationJob?.also { it.cancel() }
        val previousSource = onlineSource?.retire()
        if (online) report = null
        VideoSessions.closeFor(this)
        player.stop()
        images.memoryCache?.clear()
        mutable.update { it.withoutSession(busy = true) }
        return viewModelScope
            .async {
                var succeeded = false
                try {
                    previousWork?.join()
                    previousSource?.join()
                    sessionRead?.join()
                    withContext(Dispatchers.IO) { removalJournal.recover() }
                    succeeded = operation()
                    succeeded
                } catch (_: IOException) {
                    mutable.update { it.copy(message = "登录状态读写失败，请重试") }
                    false
                } catch (_: GeneralSecurityException) {
                    mutable.update { it.copy(message = "系统加密存储暂时不可用") }
                    false
                } catch (_: SQLiteException) {
                    mutable.update { it.copy(message = "无法清理本机账号缓存，请重试") }
                    false
                } finally {
                    restoreStateAfterTransition(promoteOnline = promoteOnlineOnSuccess && succeeded)
                }
            }.also { sessionTransition = it }
    }

    private suspend fun restoreStateAfterTransition(promoteOnline: Boolean = false) {
        val snapshot =
            runCatching {
                withContext(Dispatchers.IO) {
                    removalJournal.recover()
                    sessionStore.readSnapshotForStartup()
                }
            }.getOrNull()
        if (snapshot != null) {
            session = snapshot.activeSession
            activeAccountId = snapshot.activeAccountId
            val targetOnline = state.value.online || (promoteOnline && snapshot.activeSession?.loggedIn == true)
            val readyToBind = isolateRecoveredShares(sessionStore, shareQueue, snapshot.recoveredFromCorruption)
            recoveryIsolationPending = !readyToBind
            resetOnlineSource(snapshot.accounts, online = targetOnline)
            if (readyToBind && snapshot.activeSession?.loggedIn == true && targetOnline) {
                shareQueue.restoreAndBind(accountScope = onlineSource?.accountScope)
            } else {
                shareQueue.setActiveAccountScope(null)
            }
            mutable.update { current ->
                current.afterAccountTransition(
                    online = targetOnline,
                    loggedIn = snapshot.activeSession?.loggedIn == true,
                    accounts = snapshot.accounts,
                )
            }
        } else {
            session = null
            activeAccountId = null
            shareQueue.setActiveAccountScope(null)
            if (state.value.online || fixtureAccountTrial) {
                onlineSource = null
                withContext(Dispatchers.IO) { closeAndDetachOnlineDatabase() }
            }
            mutable.update {
                it.copy(
                    busy = false,
                    ready = !it.online && !fixtureAccountTrial,
                    loggedIn = false,
                    message = it.message ?: "系统加密存储暂时不可用，请重试",
                )
            }
        }
    }

    fun pause() {
        if (::player.isInitialized) player.pause()
    }

    fun pauseWorkspacePlayback() {
        if (!VideoSessions.owns(this)) pause()
    }

    val initializedPlayer: SingleExoPlayerManager?
        get() = if (::player.isInitialized) player else null

    fun readProbes(
        requestedId: String = "",
        channelOnly: Boolean = false,
    ) = runOperation {
        if (channelOnly) {
            readChannelProbe()
            return@runOperation
        }
        val current = state.value
        val statusId = requestedId.trim().takeIf { current.online && it.isNotEmpty() }
        if (statusId != null && !statusId.matches(statusIdPattern)) {
            mutable.update { it.copy(message = "微博 ID 或 mblogid 仅接受 1–32 位字母和数字") }
            return@runOperation
        }
        report = null
        player.pause()
        mutable.update { it.resetProbes(keepPostsAndCount = true) }
        val origin = if (current.online) null else local?.origin
        val result =
            ProbeRunner(client(), WeiboPayloads(origin)) { mutable.appendProbe(it, write = false) }.read(statusId)
        report = result
        if (result.writePost == null) {
            mutable.appendProbe(ProbeResult("可逆写探针", ProbeState.Skipped, detail = "缺少可用的关注流样本"), write = true)
        }
        val posts = (result.first.visiblePosts + result.second.visiblePosts).distinctBy(Status::id)
        val emojis = result.emojis
        val database = requireNotNull(source.value).database
        val cachedEmojis = if (current.online) database.mergeEmojis(emojis.values) else emojis
        val preview =
            posts.map {
                FeedPost(
                    it,
                    RichText.parse(it.text, cachedEmojis, it.textIsRaw),
                    RichText.parse(it.repost?.text.orEmpty(), cachedEmojis, it.repost?.textIsRaw == true),
                )
            }
        if (!current.online && posts.isNotEmpty()) {
            val readBack = database.verifyFixtureReadback(posts, emojis.values)
            mutable.appendProbe(
                ProbeResult("Room 写入与读回", if (readBack) ProbeState.Passed else ProbeState.Failed),
                write = false,
            )
        }
        mutable.update {
            it.copy(
                posts = preview,
                videos = result.videoPost.urls(),
                captureCount = result.capturedCount,
            )
        }
    }

    private suspend fun readChannelProbe() {
        report = null
        player.pause()
        val origin = if (state.value.online) null else local?.origin
        mutable.update { it.resetProbes() }
        ProbeRunner(client(), WeiboPayloads(origin)) { result ->
            mutable.appendProbe(result, write = false)
        }.readChannel()
    }

    fun writeProbes() =
        runOperation {
            val post = report?.writePost ?: return@runOperation
            mutable.update { it.copy(writeResults = emptyList()) }
            val origin = if (state.value.online) null else local?.origin
            val restored =
                ProbeRunner(
                    client(),
                    WeiboPayloads(origin),
                ) { mutable.appendProbe(it, write = true) }.reversibleWrites(post)
            if (!restored) mutable.update { it.copy(message = "写探针未全部通过，请查看各接口和撤回结果") }
        }

    fun exportFixtures() =
        runOperation {
            val current = report ?: return@runOperation
            val count = exportSanitizedFixtures(app, current, local)
            mutable.update { it.copy(message = "导出 $count 个文件 · 脱敏校验通过") }
            if (BuildConfig.DEBUG) Log.i(PROBE_TAG, "event=export files=$count sanitization=passed")
        }

    private fun Status?.urls(): List<String> = this?.videos?.mapNotNull { it.preferredUrl }.orEmpty()

    private fun client() = requireNotNull(source.value).api

    private fun runOperation(operation: suspend () -> Unit) {
        if (state.value.busy) return
        mutable.update { it.copy(busy = true, message = null) }
        operationJob =
            viewModelScope.launch {
                try {
                    operation()
                } catch (_: IOException) {
                    mutable.update { it.copy(message = "读写失败，请重试") }
                } catch (_: GeneralSecurityException) {
                    mutable.update { it.copy(message = "系统加密存储暂时不可用") }
                } catch (_: IllegalStateException) {
                    mutable.update { it.copy(message = "操作校验失败，请重试") }
                } finally {
                    if (sessionTransition?.isActive != true) mutable.update { it.copy(busy = false) }
                }
            }
    }

    override fun onCleared() {
        VideoSessions.closeFor(this)
        if (::player.isInitialized) player.release()
        if (::images.isInitialized) images.shutdown()
        onlineDatabases.close()
        if (loopbackDatabase.isInitialized()) loopbackDb.close()
        local?.close()
        super.onCleared()
    }

    private companion object {
        val statusIdPattern = Regex("[A-Za-z0-9]{1,32}")
    }
}

private class OnlineDatabases(
    private val app: Application,
) {
    var activeName: String? = null
        private set
    private var active: WeiboDatabase? = null
    private val retired = mutableListOf<WeiboDatabase>()

    fun open(name: String): WeiboDatabase {
        val existing = active
        if (existing != null && activeName == name) return existing
        existing?.let { retired += it }
        activeName = name
        return WeiboDatabase.open(app, name).also { active = it }
    }

    fun detach() {
        active?.let { retired += it }
        active = null
        activeName = null
        closeRetired()
    }

    fun closeRetired() {
        retired.forEach(WeiboDatabase::close)
        retired.clear()
    }

    fun close() {
        closeRetired()
        active?.close()
    }
}

private suspend fun exportSanitizedFixtures(
    app: Application,
    report: ReadProbeReport,
    local: LocalFixtures?,
): Int =
    withContext(Dispatchers.IO) {
        val parent = app.getExternalFilesDir(null) ?: throw IOException("external files unavailable")
        val output = File(parent, "sanitized_fixtures")
        val files =
            report
                .sanitizedCaptures()
                .mapKeys { (name, _) -> "$name.json" }
                .mapValues { it.value.encodeToByteArray() } + local?.media().orEmpty()
        files.forEach { (name, bytes) ->
            val file = File(output, name)
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
        }
        files.size
    }

private const val PROBE_TAG = "WeiboM0"

private fun logFixtureReady(forcedFixture: Boolean) {
    if (BuildConfig.DEBUG && forcedFixture) Log.d("WeiboFixture", "fixture_ready")
}

private fun initialAppState(
    online: Boolean,
    hasFixtures: Boolean,
    loggedIn: Boolean,
    accounts: List<AccountSummary>,
    preferences: android.content.SharedPreferences,
): M0State {
    val mode = preferences.getString("mode", null)
    return M0State(
        online = online,
        hasFixtures = hasFixtures,
        loggedIn = loggedIn,
        busy = true,
        appearance = Appearance.entries.find { it.name == mode } ?: Appearance.System,
        palette = WeiboPalette.fromStored(preferences.getString("palette", null)),
        accounts = accounts,
    )
}

private fun MutableStateFlow<M0State>.appendProbe(
    result: ProbeResult,
    write: Boolean,
) {
    update {
        if (write) {
            it.copy(writeResults = it.writeResults + result)
        } else {
            it.copy(readResults = it.readResults + result)
        }
    }
    if (BuildConfig.DEBUG && !value.online) {
        Log.i(
            PROBE_TAG,
            "event=probe phase=${if (write) "write" else "read"} endpoint=${result.endpoint} " +
                "status=${result.status} elapsedMs=${result.elapsedMs} " +
                "result=${result.state.label} detail=${result.detail}",
        )
    }
}

private fun observePlayer(
    scope: CoroutineScope,
    player: SingleExoPlayerManager,
) {
    scope.launch {
        player.evidence.collect { evidence ->
            val frame = evidence.firstFrameMs
            if ((BuildConfig.DEBUG || BuildConfig.BUILD_TYPE == "benchmarkRelease") && evidence.rendered) {
                Log.i(
                    PROBE_TAG,
                    "event=onRenderedFirstFrame clip=${evidence.clip + 1} firstFrameMs=$frame " +
                        "decoder=${evidence.decoder} width=${evidence.width} height=${evidence.height} " +
                        "hardwareAccelerated=${evidence.hardwareAccelerated}",
                )
            }
        }
    }
}

internal fun openLoopbackDatabase(
    app: Application,
    isolated: Boolean,
    storageScope: String? = null,
): WeiboDatabase =
    when {
        isolated && storageScope != null -> WeiboDatabase.open(app, "weibo-$storageScope-v1.db")
        isolated -> Room.inMemoryDatabaseBuilder(app, WeiboDatabase::class.java).build()
        else -> WeiboDatabase.open(app, "weibo-loopback-v1.db")
    }

private fun sourceScopeKey(
    origin: String?,
    accountId: String?,
    isolated: Boolean,
    storageScope: String?,
): String =
    when {
        origin == null -> accountDatabaseName(accountId).removeSuffix(".db")
        isolated -> storageScope ?: "loopback-isolated"
        else -> "loopback"
    }

private suspend fun removeLegacyWebData(
    app: Application,
    preferences: android.content.SharedPreferences,
) {
    val needsCleanup =
        withContext(Dispatchers.IO) {
            shouldCleanWebLoginData(
                cleanedOnce = preferences.getBoolean(WEB_DATA_CLEANED, false),
                loginDirty = preferences.getBoolean(WEB_LOGIN_DIRTY, false),
                hasWebViewDir = File(app.dataDir, "app_webview").isDirectory,
            )
        }
    if (needsCleanup) {
        val legacyView = WebView(app)
        try {
            awaitWebLoginCleanup(legacyView, app)
            withContext(Dispatchers.IO) {
                preferences
                    .edit()
                    .putBoolean(WEB_DATA_CLEANED, true)
                    .putBoolean(WEB_LOGIN_DIRTY, false)
                    .apply()
            }
        } finally {
            legacyView.destroy()
        }
    }
}

internal suspend fun isolateRecoveredShares(
    hasPendingRecovery: suspend () -> Boolean,
    clearPendingRecovery: suspend () -> Boolean,
    shareQueue: PendingShareQueue,
    recovered: Boolean,
): Boolean {
    if (!recovered && !hasPendingRecovery()) {
        shareQueue.setRecoveryBlocked(false)
        return true
    }
    shareQueue.setRecoveryBlocked(true)
    val cleared = shareQueue.clearBoundShares() && clearPendingRecovery()
    if (cleared) shareQueue.setRecoveryBlocked(false)
    return cleared
}

private suspend fun isolateRecoveredShares(
    sessionStore: SessionStore,
    shareQueue: PendingShareQueue,
    recovered: Boolean,
): Boolean =
    isolateRecoveredShares(
        hasPendingRecovery = sessionStore::hasPendingRecovery,
        clearPendingRecovery = sessionStore::clearPendingRecovery,
        shareQueue = shareQueue,
        recovered = recovered,
    )

private fun configuredMediaSaver(
    context: android.content.Context,
    userAgent: String,
    origin: String?,
    preferences: kotlinx.coroutines.flow.StateFlow<com.weiboreopen.core.ReaderPreferences>,
) = lazy { MediaStoreSaver(context, userAgent, origin) { preferences.value.mediaReading.pictures } }

internal fun clearSignedOutAccountData(context: android.content.Context) {
    clearAllSharedDraftFiles(context)
    GroupCreationStore.clearAll(context)
}

private suspend fun SessionStore.challengeOwners(
    accounts: List<AccountSummary>,
    uid: String?,
    previous: Session?,
    incoming: Session,
    addNewAccount: Boolean,
): List<AccountSummary> {
    val active = accounts.firstOrNull { it.active }
    val uidOwners = if (uid != null) accounts.filter { it.uid == uid } else emptyList()
    val previousLogin = previous?.loginCookie()
    val incomingLogin = incoming.loginCookie()
    if (uidOwners.isNotEmpty()) {
        // Rechecking an unconfirmed account can challenge the same login in two local scopes.
        val sameLogin = previousLogin != null && previousLogin == incomingLogin
        val pending = active?.takeIf { !addNewAccount && it.uid == null && sameLogin }
        return (uidOwners + listOfNotNull(pending)).distinctBy { it.id }
    }
    val matched = matchingAccountForLogin(this, accounts, uid, incoming)
    return if (matched != null && !matched.active) {
        listOf(matched)
    } else {
        val owner =
            active?.takeUnless { addNewAccount || isDifferentAccountIdentity(it, uid, previousLogin, incomingLogin) }
        listOfNotNull(owner)
    }
}

private suspend fun matchingAccountForLogin(
    sessionStore: SessionStore,
    storedAccounts: List<AccountSummary>,
    resolvedUid: String?,
    incoming: Session,
): AccountSummary? {
    val byUid = if (resolvedUid != null) storedAccounts.filter { it.uid == resolvedUid } else emptyList()
    return if (byUid.isNotEmpty()) {
        matchingUidOwner(sessionStore, byUid, resolvedUid, incoming)
    } else {
        incoming
            .loginCookie()
            ?.let { sessionStore.findAccountsByLoginCookie(it) }
            ?.filter { resolvedUid == null || it.uid == null || it.uid == resolvedUid }
            ?.singleOrNull()
    }
}

private suspend fun matchingUidOwner(
    sessionStore: SessionStore,
    byUid: List<AccountSummary>,
    resolvedUid: String?,
    incoming: Session,
): AccountSummary =
    byUid.singleOrNull()
        ?: byUid.firstOrNull { it.active }
        ?: incoming
            .loginCookie()
            ?.let { sessionStore.findAccountsByLoginCookie(it) }
            ?.filter { it.uid == resolvedUid }
            ?.singleOrNull()
        ?: byUid.maxBy { it.savedAtEpochMs }

@Suppress("LongParameterList") // Bundles account-matching inputs for single atomic vault update.
internal suspend fun persistIncomingAccount(
    sessionStore: SessionStore,
    newSession: Session,
    addNewAccount: Boolean,
    storedAccounts: List<AccountSummary>,
    resolvedUid: String?,
    previousLogin: String?,
    incomingLogin: String?,
    resolvedDisplayName: String? = null,
    resolvedAvatarUrl: String? = null,
): String? {
    val activeSummary = storedAccounts.firstOrNull { it.active }
    val existing = matchingAccountForLogin(sessionStore, storedAccounts, resolvedUid, newSession)
    val target =
        existing ?: activeSummary.takeUnless {
            addNewAccount ||
                previousLogin == null ||
                isDifferentAccountIdentity(activeSummary, resolvedUid, previousLogin, incomingLogin)
        }
    return when {
        target != null -> {
            val uid = resolvedUid ?: target.uid
            sessionStore.upsertAccount(
                id = target.id,
                uid = uid,
                displayName = preferredAccountDisplayName(resolvedDisplayName, target.displayName, uid),
                avatarUrl = resolvedAvatarUrl ?: target.avatarUrl,
                session = newSession,
                makeActive = true,
            )
            target.id
        }
        else -> {
            // No verified owner for the previous local scope: preserve it and allocate a new account.
            val id = UUID.randomUUID().toString()
            val name = preferredAccountDisplayName(resolvedDisplayName, null, resolvedUid)
            sessionStore.upsertAccount(id, resolvedUid, name, resolvedAvatarUrl, newSession, makeActive = true)
            id
        }
    }
}

internal class AccountChallengeRegistry {
    private val entries = mutableMapOf<String, ApiResult.SessionChallenge>()

    fun record(
        accountId: String?,
        challenge: ApiResult.SessionChallenge,
    ) {
        recordScope(scopeOf(accountId), challenge)
    }

    fun recordScope(
        accountScope: String,
        challenge: ApiResult.SessionChallenge,
    ) {
        entries[accountScope] = challenge
    }

    fun activeFor(accountId: String?): ApiResult.SessionChallenge? = entries[scopeOf(accountId)]

    fun clearAccount(accountId: String?) {
        entries.remove(scopeOf(accountId))
    }

    fun clearAll() {
        entries.clear()
    }

    private fun scopeOf(accountId: String?): String = accountDatabaseName(accountId).removeSuffix(".db")
}

internal sealed interface UidProbeResult {
    data class Resolved(
        val uid: String,
        val displayName: String? = null,
        val avatarUrl: String? = null,
    ) : UidProbeResult

    data class Challenged(
        val challenge: ApiResult.SessionChallenge,
        val resolvedUid: String? = null,
    ) : UidProbeResult

    data object Unavailable : UidProbeResult
}

internal fun uidProbeResultFrom(result: WeiboResult<String>): UidProbeResult =
    when (result) {
        is WeiboResult.Success -> UidProbeResult.Resolved(result.value)
        is WeiboResult.Failure ->
            when (val api = result.result) {
                is ApiResult.SessionChallenge -> UidProbeResult.Challenged(api)
                else -> UidProbeResult.Unavailable
            }
    }

internal fun isDifferentAccountIdentity(
    activeSummary: AccountSummary?,
    resolvedUid: String?,
    previousLogin: String?,
    incomingLogin: String?,
): Boolean {
    val activeUid = activeSummary?.uid
    val confirmedSameUid = resolvedUid != null && activeUid != null && resolvedUid == activeUid
    val confirmedDiffUid = resolvedUid != null && activeUid != null && resolvedUid != activeUid
    val cookieChanged = previousLogin != null && incomingLogin?.let { it != previousLogin } == true
    return confirmedDiffUid || (!confirmedSameUid && cookieChanged)
}
