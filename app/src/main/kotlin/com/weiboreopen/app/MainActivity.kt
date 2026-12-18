package com.weiboreopen.app

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.core.app.MultiWindowModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import coil3.compose.setSingletonImageLoaderFactory
import com.weiboreopen.app.design.LocalDockPosition
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalSwipeUnderlay
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.ReaderStyle
import com.weiboreopen.app.design.SwipeUnderlay
import com.weiboreopen.app.design.WeiboDesignTheme
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.swipeUnderlay
import com.weiboreopen.app.media.LocalMediaGeometryCache
import com.weiboreopen.app.media.MediaGeometryCache
import com.weiboreopen.app.ui.components.LocalReadingSelectionEnabled
import com.weiboreopen.core.Author
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.MessageCategory
import com.weiboreopen.core.Status
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import android.graphics.Color as AndroidColor

private const val MAX_BADGE_COUNT = 99

open class MainActivity : ComponentActivity() {
    private val model by lazy { ViewModelProvider(this)[WeiboAppViewModel::class.java] }
    internal val projectModel by lazy { ViewModelProvider(this)[ProjectModel::class.java] }
    private var readingDiagnostics: ReadingDiagnostics? = null
    internal open val isStartupTrialEntry = false

    internal open fun readStartupTrialOptions(): FixtureReadOptions? = null

    private var startupTrialOptions: FixtureReadOptions? = null
    private var startupEntry = false
    private var systemBarsDark: Boolean? = null
    private var overlaySystemBarsDark: Boolean? = null

    private fun forceLoopback(): Boolean =
        startupTrialOptions != null ||
            BuildConfig.BUILD_TYPE == "benchmarkRelease" ||
            BuildConfig.BUILD_TYPE == "nonMinifiedRelease" ||
            (BuildConfig.DEBUG && intent.getBooleanExtra("loopback", false))

    private fun isolatedLoopback(): Boolean =
        startupTrialOptions != null ||
            BuildConfig.DEBUG &&
            forceLoopback() &&
            intent.getBooleanExtra("isolated_loopback", false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!prepareStartup(savedInstanceState)) return
        if (savedInstanceState == null) readingDiagnostics = intent.readingDiagnostics
        val nightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        applySystemBars(nightMode == Configuration.UI_MODE_NIGHT_YES)
        val accountTrial =
            intent.getBooleanExtra("fixture_account_trial", false) &&
                persistentFixtureScope(isolatedLoopback(), intent.getStringExtra("fixture_storage_id")) != null
        val receivesShare = !accountTrial && hasIncomingShare(intent)
        if (savedInstanceState == null && !isStartupTrialEntry && receivesShare) {
            model.receiveShareIntent(intent)
        }
        initializeModel()
        setContent {
            val state by model.state.collectAsState()
            val source by model.source.collectAsState()
            val readerPrefs by model.readerPreferences.collectAsState()
            val dark =
                when (state.appearance) {
                    Appearance.System -> isSystemInDarkTheme()
                    Appearance.Light -> false
                    Appearance.Dark -> true
                }
            SideEffect { if (systemBarsDark != dark) applySystemBars(dark) }
            val readerStyle =
                remember(readerPrefs) {
                    ReaderStyle(
                        readerPrefs.fontScale,
                        readerPrefs.lineSpacing,
                        readerPrefs.longPressToLike,
                        readerPrefs.mediaReading,
                        readerPrefs.feedReading,
                    )
                }
            WeiboDesignTheme(dark, state.palette) {
                CompositionLocalProvider(
                    LocalReaderStyle provides readerStyle,
                    LocalReadingDiagnostics provides readingDiagnostics,
                ) {
                    val current = source
                    if (state.ready && current != null) {
                        setSingletonImageLoaderFactory { model.images }
                        WeiboApp(
                            model = model,
                            source = current,
                            state = state,
                        )
                    } else {
                        StartupScreen(state.message) {
                            initializeModel()
                        }
                    }
                }
            }
        }
    }

    private fun prepareStartup(savedInstanceState: Bundle?): Boolean {
        if (isStartupTrialEntry) startupTrialOptions = readStartupTrialOptions()
        if (isStartupTrialEntry && startupTrialOptions == null) {
            finish()
            return false
        }
        val launcher =
            savedInstanceState == null &&
                intent.action == Intent.ACTION_MAIN &&
                intent.hasCategory(Intent.CATEGORY_LAUNCHER)
        startupEntry = processStartupEntry.claim(launcher && (!forceLoopback() || isStartupTrialEntry))
        return true
    }

    private fun initializeModel() {
        model.initialize(
            forceLoopback(),
            isolatedLoopback(),
            startupTrialOptions ?: FixtureReadOptions(
                intent.getBooleanExtra("fixture_dm_404", false),
                intent.getStringExtra("fixture_fail_once"),
                intent.getStringExtra("fixture_message_read_id"),
                intent.getStringExtra("fixture_dm_read_stage"),
                intent.getBooleanExtra("fixture_mute_comparison", false),
                intent.getStringExtra("fixture_storage_id"),
                intent.getBooleanExtra("fixture_reading_bc", false),
                intent.getBooleanExtra("fixture_reading_b_calibrated", false),
                intent.getBooleanExtra("fixture_profile_relations", false),
                intent.getBooleanExtra("fixture_detail_pages", false),
                intent.getBooleanExtra("fixture_reading_time_order", false),
                intent.getBooleanExtra("fixture_account_trial", false),
            ),
            startupEntry,
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (isStartupTrialEntry) return
        model.startupRefresh.cancel()
        setIntent(intent)
        if (hasIncomingShare(intent)) model.receiveShareIntent(intent)
        if (BuildConfig.DEBUG && intent.getBooleanExtra("loopback", false)) model.setSource(online = false)
    }

    override fun onStop() {
        readingDiagnostics?.stop()
        if (!isStartupTrialEntry || startupTrialOptions != null) model.pauseWorkspacePlayback()
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        if (!isStartupTrialEntry && !forceLoopback() && !model.isFixtureAccountTrial) {
            lifecycleScope.launch { projectModel.communityPrompt.foreground() }
        }
    }

    override fun onResume() {
        super.onResume()
        restoreSystemBarsAppearance()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) restoreSystemBarsAppearance()
    }

    internal fun applySystemBars(dark: Boolean) {
        val style =
            if (dark) {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        systemBarsDark = dark
        restoreSystemBarsAppearance()
    }

    internal fun setSystemBarsOverlay(dark: Boolean?) {
        overlaySystemBarsDark = dark
        restoreSystemBarsAppearance()
    }

    private fun restoreSystemBarsAppearance() {
        val dark = overlaySystemBarsDark ?: systemBarsDark ?: return
        window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

internal enum class HomeTab(
    val label: String,
    val icon: Int,
) {
    Feed("微博", R.drawable.ic_feed),
    Messages("消息", R.drawable.ic_messages),
    Discover("热门", R.drawable.ic_discover),
    Profile("我的", R.drawable.ic_login),
    Settings("设置", R.drawable.ic_settings),
}

internal sealed interface AppPage {
    data class Detail(
        val post: Status,
    ) : AppPage

    data class Profile(
        val uid: String,
    ) : AppPage

    data class Search(
        val topic: String,
    ) : AppPage {
        val entryId =
            java.util.UUID
                .randomUUID()
                .toString()
    }

    data class DirectChat(
        val peer: Author,
        val fallbackSummary: DirectMessageThread? = null,
    ) : AppPage

    data class Relations(
        val uid: String,
        val followers: Boolean,
    ) : AppPage

    data object DraftBox : AppPage

    data object BrowseHistory : AppPage

    data object Saved : AppPage

    data object GroupManager : AppPage

    data object AccountManager : AppPage

    data class Login(
        val addAccount: Boolean = false,
    ) : AppPage
}

@Composable
private fun StartupScreen(
    message: String?,
    onRetry: () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(LocalWeiboColors.current.background), contentAlignment = Alignment.Center) {
        if (message == null) WeiboLoadingSkeleton(label = "正在打开微博") else WeiboErrorState(message, onRetry)
    }
}

@Composable
private fun rememberWorkspaceSnapshots(
    model: WeiboAppViewModel,
    source: AppSource,
): WorkspaceSnapshots? {
    val context = LocalContext.current.applicationContext
    return key(model, source, context) {
        produceState<WorkspaceSnapshots?>(null) {
            value = WorkspaceSnapshots.load(context, model, source)
        }.value
    }
}

@Composable
internal fun WeiboApp(
    model: WeiboAppViewModel,
    source: AppSource,
    state: M0State,
) {
    var tab by rememberSaveable { mutableStateOf(HomeTab.Feed) }
    var settingsOrigin by rememberSaveable { mutableStateOf(HomeTab.Feed) }
    val homeRetaps = remember(source) { mutableStateMapOf<HomeTab, FeedRetap>() }
    val feedRetaps = remember(source) { FeedRetapTracker() }
    val reader by model.readerPreferences.collectAsState()
    LaunchedEffect(reader.hideHotTab) {
        if (reader.hideHotTab && tab == HomeTab.Discover) tab = HomeTab.Feed
    }
    val navigateTab: (HomeTab) -> Unit = { destination ->
        if (destination == HomeTab.Settings && tab != destination) settingsOrigin = tab
        if (destination != tab) model.startupRefresh.cancel()
        feedRetaps.reset()
        tab = destination
    }
    var loginPage by remember { mutableStateOf<AppPage.Login?>(null) }
    var returnToAccountsAfterLogin by remember { mutableStateOf(false) }
    val pages = remember(source) { restoredPages(returnToAccountsAfterLogin) }
    val navigate =
        workspaceNavigation(model, source, pages) { target ->
            returnToAccountsAfterLogin = pages.lastOrNull() == AppPage.AccountManager
            loginPage = target
        }
    val closeLogin: () -> Unit = {
        loginPage = null
        returnToAccountsAfterLogin = false
    }
    val workspace = rememberActiveWorkspace(model, source, navigate) ?: return StartupScreen(null) {}
    val mediaGeometry = remember(source) { MediaGeometryCache() }
    val challenge by source.api.sessionChallenge.collectAsState()
    WeiboAppEffects(workspace, state, challenge != null)
    val visiblePages = if (state.canReadTimeline) pages.toList() else emptyList()
    val page = loginPage ?: visiblePages.lastOrNull()
    ObservePipMainRoute(LocalContext.current, source, tab, page)
    val onSelectTab: (HomeTab) -> Unit = { selected ->
        if (selected == tab && selected in primaryTabs) {
            homeRetaps[selected] = feedRetaps.tap(android.os.SystemClock.elapsedRealtime())
        } else {
            navigateTab(selected)
        }
    }
    WeiboAppScaffold(
        AppScaffoldHost(
            workspace = workspace,
            mediaGeometry = mediaGeometry,
            visiblePages = visiblePages,
            tab = tab,
            settingsOrigin = settingsOrigin.visibleOrigin(reader.hideHotTab),
            state = state,
            challenged = challenge != null,
            homeRetaps = homeRetaps,
            loginPage = loginPage,
            back = workspaceBackHandler(model, workspace, pages),
            onNavigateTab = navigateTab,
            onSelectTab = onSelectTab,
            onCloseLogin = closeLogin,
        ),
    )
}

private fun HomeTab.visibleOrigin(hideHot: Boolean): HomeTab =
    if (hideHot && this == HomeTab.Discover) HomeTab.Feed else this

private fun restoredPages(returnToAccounts: Boolean) =
    mutableStateListOf<AppPage>().apply {
        if (returnToAccounts) add(AppPage.AccountManager)
    }

private data class AppScaffoldHost(
    val workspace: AppWorkspace,
    val mediaGeometry: MediaGeometryCache,
    val visiblePages: List<AppPage>,
    val tab: HomeTab,
    val settingsOrigin: HomeTab,
    val state: M0State,
    val challenged: Boolean,
    val homeRetaps: Map<HomeTab, FeedRetap>,
    val loginPage: AppPage.Login?,
    val back: (AppPage) -> Unit,
    val onNavigateTab: (HomeTab) -> Unit,
    val onSelectTab: (HomeTab) -> Unit,
    val onCloseLogin: () -> Unit,
)

@Composable
private fun rememberActiveWorkspace(
    model: WeiboAppViewModel,
    source: AppSource,
    navigate: (AppPage) -> Unit,
): AppWorkspace? {
    val context = LocalContext.current
    val snackbar = remember(source) { SnackbarHostState() }
    val snapshots = rememberWorkspaceSnapshots(model, source) ?: return null
    return remember(source, context) { AppWorkspace(source, model, snackbar, context, snapshots, navigate) }
}

internal fun MutableList<AppPage>.removePageByIdentity(target: AppPage): Boolean {
    val index = indexOfLast { it === target }
    if (index < 0) return false
    removeAt(index)
    return true
}

private fun workspaceBackHandler(
    model: WeiboAppViewModel,
    workspace: AppWorkspace,
    pages: MutableList<AppPage>,
): (AppPage) -> Unit =
    { target ->
        val wasTop = pages.lastOrNull() === target
        if (pages.removePageByIdentity(target)) {
            if (wasTop) model.pauseWorkspacePlayback()
            workspace.removePage(target, pages)
        }
    }

@Composable
private fun WeiboAppScaffold(host: AppScaffoldHost) {
    val page = host.loginPage ?: host.visiblePages.lastOrNull()
    val handlesBack = page is AppPage.Detail || page == AppPage.GroupManager
    BackHandler(page != null && !handlesBack && host.loginPage == null) { page?.let(host.back) }
    BackHandler(page == null && host.tab == HomeTab.Profile) { host.onNavigateTab(HomeTab.Feed) }
    Box(Modifier.fillMaxSize()) {
        WorkspaceProviders(host.workspace, host.mediaGeometry, host.state.canReadTimeline) {
            WorkspaceScreens(host)
        }
        host.loginPage?.let { activeLogin ->
            LoginModalOverlay(activeLogin, host.workspace.model, host.state, host.onCloseLogin)
        }
    }
}

@Composable
private fun LoginModalOverlay(
    login: AppPage.Login,
    model: WeiboAppViewModel,
    state: M0State,
    onClose: () -> Unit,
) {
    if (model.isFixtureAccountTrial) return
    val colors = LocalWeiboColors.current
    Scaffold(containerColor = colors.surface) { padding ->
        Box(Modifier.fillMaxSize()) {
            StatusBarSurfaceBackdrop()
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                LoginScreen(
                    loggedIn = state.loggedIn && !login.addAccount,
                    busy = state.busy,
                    message = state.message,
                    onSession = { session -> model.saveSession(session, addNewAccount = login.addAccount) },
                    title = if (login.addAccount) "添加账号" else "官方登录",
                    onFinished = onClose,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun WorkspaceProviders(
    workspace: AppWorkspace,
    mediaGeometry: MediaGeometryCache,
    showOverlays: Boolean,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalAppWorkspace provides workspace,
        LocalHomeDiscovery provides rememberHomeDiscovery(workspace),
        LocalMediaGeometryCache provides mediaGeometry,
        LocalReadingSelectionEnabled provides false,
    ) {
        Box(Modifier.fillMaxSize()) {
            key(workspace.source) {
                content()
                if (showOverlays) AppOverlays()
            }
        }
    }
}

private fun workspaceNavigation(
    model: WeiboAppViewModel,
    source: AppSource,
    pages: MutableList<AppPage>,
    onLogin: (AppPage.Login) -> Unit,
): (AppPage) -> Unit =
    { target ->
        model.startupRefresh.cancel()
        if (!model.startupTrial.active || target !is AppPage.Login) navigateToPage(target, pages, source, onLogin)
    }

private fun navigateToPage(
    target: AppPage,
    pages: MutableList<AppPage>,
    source: AppSource,
    onLogin: (AppPage.Login) -> Unit,
) {
    if (target is AppPage.Login) {
        onLogin(target)
    } else if (pages.lastOrNull() != target) {
        if (target is AppPage.Detail) source.scope.launch { source.repository.recordBrowseHistory(target.post) }
        pages.add(target)
    }
}

@Composable
private fun AccountTransitionFeedback(
    message: String?,
    workspace: AppWorkspace,
) {
    LaunchedEffect(message) { message?.let { workspace.notice(it) } }
}

@Composable
private fun WeiboAppEffects(
    workspace: AppWorkspace,
    state: M0State,
    challenged: Boolean,
) {
    val source = workspace.source
    DisposableEffect(workspace) { onDispose { workspace.clear() } }
    AccountTransitionFeedback(state.message, workspace)
    val needsLogin = state.online && (challenged || !state.loggedIn)
    val needsProfileSync = needsActiveProfileSync(state, challenged)
    LaunchedEffect(source, needsLogin, needsProfileSync) {
        if (!needsLogin) {
            workspace.messagePage.prewarmCache()
            source.request { source.repository.syncEmojis() }
            workspace.refreshUnread()
            if (needsProfileSync) {
                hydrateActiveAccountProfile(workspace, source)
            }
        }
    }
    PendingShareEffects(workspace, state)
}

@Composable
private fun PendingShareEffects(
    workspace: AppWorkspace,
    state: M0State,
) {
    val source = workspace.source
    val pendingShares by workspace.model.pendingShares.collectAsState()
    val activeEditor by source.editor.state.collectAsState()
    val readyShare =
        pendingShares
            .firstOrNull { it.targetAccountScope == source.accountScope }
            ?.takeIf { it.isClaimableBy(source.accountScope) }
    LaunchedEffect(readyShare?.id, state.canReadTimeline, source, activeEditor == null) {
        if (readyShare != null && state.canReadTimeline && activeEditor == null) {
            claimReadyPendingShare(workspace, source, readyShare)
        }
    }
}

private suspend fun claimReadyPendingShare(
    workspace: AppWorkspace,
    source: AppSource,
    readyShare: PendingShare,
) {
    if (readyShare.text.isEmpty() && readyShare.imageUris.isEmpty() && readyShare.failedImageCount > 0) {
        val live = workspace.model.claimPendingShare(readyShare.id, source.accountScope)
        if (live != null) {
            workspace.notice("分享的 ${live.failedImageCount} 张图片读取失败，请重新分享")
            workspace.model.consumePendingShare(readyShare.id)
        }
        return
    }
    val claimed =
        try {
            source.editor.openPersistedShare(readyShare.id) {
                workspace.model.claimPendingShare(readyShare.id, source.accountScope)
            }
        } catch (_: java.io.IOException) {
            workspace.notice("分享图片读取失败，请重试")
            null
        }
    if (claimed != null) {
        if (claimed.failedImageCount > 0) {
            workspace.notice("有 ${claimed.failedImageCount} 张分享图片读取失败，请检查后再发布")
        }
        workspace.model.consumePendingShare(readyShare.id)
    }
}

@Composable
private fun rememberWorkspaceHolder(
    workspace: AppWorkspace,
    tab: HomeTab,
    state: M0State,
): SaveableStateHolder {
    val holder = rememberSaveableStateHolder()
    val active = tab == HomeTab.Messages && state.canReadTimeline
    LaunchedEffect(workspace, holder, active, state.online, state.canReadTimeline) {
        if (!active) {
            if (!state.canReadTimeline || workspace.activeMessagePageOrNull()?.isOverview() == false) {
                holder.removeState(pageKey(null, HomeTab.Messages, state.online))
            }
            if (state.canReadTimeline) {
                workspace.resetMessageTabNavigation()
            } else {
                workspace.closeMessagePage()
            }
        }
    }
    return holder
}

private fun MessagesStateOwner.isOverview(): Boolean =
    state.activeCategory == MessageCategory.DirectMessages && !state.subscriptionOnly

@Composable
private fun workspaceSwipeEnabled(host: AppScaffoldHost): Boolean {
    val app = host.workspace
    if (host.visiblePages.isNotEmpty() || host.loginPage != null || host.tab !in primaryTabs) return false
    val editorState = app.source.editor.state
    val editing by remember(editorState) { editorState.map { it != null }.distinctUntilChanged() }
        .collectAsState(initial = true)
    val exposed = timelineVisibility(app.media == null, app) == TimelineVisibility.Exposed
    val sheetOpen = app.shareSheetPost != null || app.moreSheetPost != null || app.keywordPost != null
    val overview = host.tab != HomeTab.Messages || !host.state.canReadTimeline || app.messagePage.isOverview()
    return exposed && overview && !sheetOpen && !editing && app.pendingEditHistoryStatusId == null
}

@Composable
private fun WorkspaceScreens(host: AppScaffoldHost) {
    val app = host.workspace
    val pages = host.visiblePages
    val tab = if (host.tab == HomeTab.Settings) host.settingsOrigin else host.tab
    val state = host.state
    val underlay = remember { SwipeUnderlay() }
    val holder = rememberWorkspaceHolder(app, tab, state)
    val settings = host.tab == HomeTab.Settings
    val drawer = rememberHomeDrawerMotion(app.drawerOpen) { app.drawerOpen = it }
    val settingsUnderlay = remember { SwipeUnderlay() }
    BoxWithConstraints(retainReadingViewport(app.media != null || VideoSessions.owns(app.model))) {
        val shell = HomeShell(null, tab, maxWidth >= 600.dp)
        val exposed = pages.isEmpty() && app.media == null
        Scaffold(
            modifier =
                Modifier.swipeUnderlay(underlay.takeIf { pages.size == 1 }).coveredBy(
                    !exposed || app.drawerOpen || app.groupPickerOpen || app.accountSwitcherOpen,
                ),
            containerColor = LocalWeiboColors.current.background,
            snackbarHost = { if (exposed && !VideoSessions.owns(app.model)) SnackbarHost(app.snackbar) },
        ) { padding ->
            Box(Modifier.fillMaxSize()) {
                StatusBarSurfaceBackdrop()
                val content = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                WorkspaceRow(
                    host,
                    shell,
                    holder,
                    exposed && !settings && host.loginPage == null,
                    drawer,
                    content.swipeUnderlay(settingsUnderlay.takeIf { settings }).coveredBy(settings),
                )
                if (settings) {
                    Box(content) {
                        CompositionLocalProvider(
                            LocalSwipeUnderlay provides settingsUnderlay,
                            LocalHomePageActive provides host.settingsVisible(exposed),
                        ) {
                            holder.SaveableStateProvider(pageKey(null, HomeTab.Settings, state.online)) {
                                WorkspaceContent(host, null)
                            }
                        }
                    }
                }
            }
        }
        if (exposed) HomePanels(host.onNavigateTab, drawer)
        SecondaryStack(host, holder, underlay)
    }
}

@Composable
private fun WorkspaceRow(
    host: AppScaffoldHost,
    shell: HomeShell,
    holder: SaveableStateHolder,
    exposed: Boolean,
    drawer: HomeDrawerMotion,
    modifier: Modifier = Modifier,
) {
    val app = host.workspace
    val tab = shell.tab
    val basePage = shell.page
    val state = host.state
    val prefs by app.model.readerPreferences.collectAsState()
    val home = basePage == null && tab in primaryTabs
    val pager = if (home) rememberHomePager(tab, prefs.hideHotTab, drawer, host.onNavigateTab) else null
    val select: (HomeTab) -> Unit = { destination ->
        if (pager == null || destination == tab) host.onSelectTab(destination) else pager.select(destination)
    }
    val unreadTotal = visibleUnreadTotal(app.unreadSummary)
    Row(modifier.fillMaxSize()) {
        if (shell.rail) WideNavigation(tab, unreadTotal, select, state.canReadTimeline)
        Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 680.dp).fillMaxSize()) {
                if (state.shouldShowLoginNotice(host.challenged, basePage)) {
                    LoginNotice { app.navigate(AppPage.Login()) }
                }
                if (pager != null) {
                    HomeTabPager(
                        pager,
                        enabled = exposed && workspaceSwipeEnabled(host),
                        exposed = timelineVisibility(exposed, app) == TimelineVisibility.Exposed,
                    ) { entry ->
                        WorkspaceTab(host, shell.copy(tab = entry), holder, exposed && entry == tab)
                    }
                } else if (shell.isProfile) {
                    com.weiboreopen.app.design.ParallaxSwipeBackContainer(
                        onBack = { host.onNavigateTab(HomeTab.Feed) },
                    ) {
                        WorkspaceTab(host, shell, holder, exposed)
                    }
                } else {
                    WorkspaceTab(host, shell, holder, exposed)
                }
            }
            if (shell.showDock && pager != null) {
                CompositionLocalProvider(LocalDockPosition provides { pager.position }) {
                    FloatingNavigation(
                        tab,
                        unreadTotal,
                        select,
                        Modifier.align(Alignment.BottomCenter),
                        tab != HomeTab.Feed || app.dockVisible,
                        state.canReadTimeline,
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceTab(
    host: AppScaffoldHost,
    shell: HomeShell,
    holder: SaveableStateHolder,
    exposed: Boolean,
) {
    Column(Modifier.fillMaxSize()) {
        if (shell.hasHeader) HomeTabHeader(shell.tab) { host.onNavigateTab(HomeTab.Feed) }
        holder.SaveableStateProvider(pageKey(shell.page, shell.tab, host.state.online)) {
            CompositionLocalProvider(
                LocalHomeDockPadding provides shell.dockPadding,
                LocalTimelineVisibility provides timelineVisibility(exposed, host.workspace),
            ) {
                WorkspaceContent(host, shell.page, shell.tab)
            }
        }
    }
}

@Composable
private fun WorkspaceContent(
    host: AppScaffoldHost,
    basePage: AppPage?,
    tab: HomeTab = host.tab,
) {
    AppContent(
        page = basePage,
        tab = tab,
        state = host.state,
        homeRetapTick = host.homeRetaps[tab] ?: FeedRetap(),
        navigate = host.workspace.navigate,
        back = { basePage?.let(host.back) },
        onSettings = { host.onNavigateTab(HomeTab.Settings) },
        onBackHome = { host.onNavigateTab(host.settingsOrigin) },
        onBackProfile = { host.onNavigateTab(HomeTab.Feed) },
    )
}

@Composable
private fun HomeTabHeader(
    tab: HomeTab,
    onBackHome: () -> Unit,
) {
    if (tab == HomeTab.Profile) {
        com.weiboreopen.app.ui.settings
            .SettingsTopBar(tab.label, onBack = onBackHome)
    } else {
        HomeHeader(tab.label)
    }
}

@Composable
private fun StatusBarSurfaceBackdrop() {
    Spacer(
        Modifier
            .fillMaxWidth()
            .windowInsetsTopHeight(WindowInsets.statusBars)
            .background(LocalWeiboColors.current.surface),
    )
}

// Hold the reading viewport during a full-screen rotation while the portrait window is unavailable.
@Composable
private fun retainReadingViewport(mediaOpen: Boolean): Modifier {
    val activity = LocalActivity.current as? ComponentActivity
    var multiWindow by remember(activity) { mutableStateOf(activity?.isInMultiWindowMode == true) }
    DisposableEffect(activity) {
        val listener = Consumer<MultiWindowModeChangedInfo> { multiWindow = it.isInMultiWindowMode }
        activity?.addOnMultiWindowModeChangedListener(listener)
        onDispose { activity?.removeOnMultiWindowModeChangedListener(listener) }
    }
    val page =
        if (multiWindow) {
            Modifier
        } else {
            val viewport = remember { ReadingViewport() }
            val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            Modifier.layout { measurable, incoming ->
                val placeable = measurable.measure(viewport.constraints(incoming, mediaOpen, landscape))
                layout(incoming.maxWidth, incoming.maxHeight) {
                    placeable.placeRelative(0, 0)
                }
            }
        }
    return page.fillMaxSize().background(LocalWeiboColors.current.background)
}

private class ReadingViewport {
    private var reading: Constraints? = null
    private var retaining = false

    fun constraints(
        incoming: Constraints,
        mediaOpen: Boolean,
        landscape: Boolean,
    ): Constraints {
        val hold = (mediaOpen || retaining) && landscape
        retaining = mediaOpen || hold
        if (!hold || reading == null) reading = incoming
        return requireNotNull(reading)
    }
}

private fun AppScaffoldHost.settingsVisible(exposed: Boolean) = exposed && loginPage == null && !workspace.drawerOpen

private fun timelineVisibility(
    exposed: Boolean,
    app: AppWorkspace,
): TimelineVisibility =
    when {
        !exposed || app.groupPickerOpen || app.accountSwitcherOpen -> TimelineVisibility.Covered
        app.drawerOpen -> TimelineVisibility.Drawer
        else -> TimelineVisibility.Exposed
    }

@Composable
private fun visibleUnreadTotal(summary: com.weiboreopen.core.UnreadSummary): Int =
    LocalReaderStyle.current.feedReading.unreadBadges
        .apply(summary)
        .total

private fun M0State.shouldShowLoginNotice(
    challenged: Boolean,
    page: AppPage?,
): Boolean = online && challenged && loggedIn && page !is AppPage.Login

private data class HomeShell(
    val page: AppPage?,
    val tab: HomeTab,
    val wide: Boolean,
) {
    val isProfile get() = tab == HomeTab.Profile && page == null
    val showDock get() = page == null && !wide && tab in primaryTabs
    val dockPadding get() = if (showDock) HomeDockPadding else 0.dp
    val rail get() = page == null && wide
    val hasHeader get() = page == null && tab == HomeTab.Discover
}

@Composable
private fun SecondaryStack(
    host: AppScaffoldHost,
    holder: SaveableStateHolder,
    underlay: SwipeUnderlay,
) {
    val pages = host.visiblePages
    val top = pages.lastIndex
    val parent = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
    val inactive =
        remember(parent) {
            object : OnBackPressedDispatcherOwner by parent {
                override val onBackPressedDispatcher = OnBackPressedDispatcher()
            }
        }
    for (index in maxOf(0, top - 1)..top) {
        val page = pages[index]
        val id = "${pageKey(page, host.tab, host.state.online)}:$index"
        key(id) {
            val active = index == top && host.workspace.media == null && host.loginPage == null
            val previous = underlay.takeIf { index < top }
            Box(Modifier.fillMaxSize().swipeUnderlay(previous).coveredBy(!active)) {
                CompositionLocalProvider(
                    LocalSwipeUnderlay provides underlay.takeIf { active },
                    LocalOnBackPressedDispatcherOwner provides if (active) parent else inactive,
                    LocalHomePageActive provides active,
                    LocalReadingSelectionEnabled provides (active && page is AppPage.Detail),
                ) {
                    holder.SaveableStateProvider(id) {
                        if (page is AppPage.Detail) {
                            DetailPane(page, { host.back(page) }, active)
                        } else {
                            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
                                WorkspaceContent(host, page)
                            }
                        }
                    }
                }
                if (active) SnackbarHost(host.workspace.snackbar, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

private fun Modifier.coveredBy(covered: Boolean): Modifier =
    if (covered) {
        clearAndSetSemantics { }.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach {
                        it.consume()
                    }
                }
            }
        }
    } else {
        this
    }

private fun pageKey(
    page: AppPage?,
    tab: HomeTab,
    online: Boolean,
): String =
    when (page) {
        is AppPage.Detail -> "$online:detail:${page.post.id}"
        is AppPage.Profile -> "$online:profile:${page.uid}"
        is AppPage.Search -> "$online:search:${page.entryId}"
        is AppPage.DirectChat -> "$online:dm:${page.peer.id}"
        is AppPage.Relations -> "$online:relations:${page.uid}:${page.followers}"
        AppPage.DraftBox, AppPage.BrowseHistory, AppPage.Saved, AppPage.GroupManager,
        AppPage.AccountManager,
        -> "$online:${page.javaClass.simpleName}"
        is AppPage.Login -> "login:${page.addAccount}"
        null -> "$online:${tab.name}"
    }

@Composable
private fun LoginNotice(login: () -> Unit) {
    com.weiboreopen.app.design.WeiboButton(
        label = "登录状态已过期 · 去重新验证",
        onClick = login,
        modifier = Modifier.padding(horizontal = 12.dp),
    )
}

@Composable
private fun WideNavigation(
    tab: HomeTab,
    unreadTotal: Int,
    navigate: (HomeTab) -> Unit,
    composeEnabled: Boolean,
) {
    val app = LocalAppWorkspace.current
    val reader by app.model.readerPreferences.collectAsState()
    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
        visiblePrimaryTabs(reader.hideHotTab).forEach { entry ->
            NavigationRailItem(
                selected = tab == entry,
                onClick = { navigate(entry) },
                icon = { TabIcon(entry, if (entry == HomeTab.Messages) unreadTotal else 0) },
                label = { Text(entry.label) },
            )
        }
        if (tab == HomeTab.Feed && composeEnabled && !reader.hideComposeButton) {
            com.weiboreopen.app.ui.components.SocialIconButton(
                com.weiboreopen.app.ui.components.SocialGlyph.Add,
                app.source.editor::openNewPost,
                label = "写微博",
            )
        }
    }
}

@Composable
private fun TabIcon(
    tab: HomeTab,
    badgeCount: Int,
) {
    val icon = @Composable {
        Icon(
            painterResource(tab.icon),
            contentDescription = null,
            modifier = Modifier.size(22.dp),
        )
    }
    if (badgeCount > 0) {
        val label = if (badgeCount > MAX_BADGE_COUNT) "99+" else badgeCount.toString()
        BadgedBox(badge = { Badge { Text(label) } }) { icon() }
    } else {
        icon()
    }
}
