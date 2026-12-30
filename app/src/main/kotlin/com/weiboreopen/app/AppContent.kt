package com.weiboreopen.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.ParallaxSwipeBackContainer
import com.weiboreopen.app.design.SwipeBackOptions
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.app.ui.discover.DiscoverAction
import com.weiboreopen.app.ui.discover.DiscoverBrowsePositions
import com.weiboreopen.app.ui.discover.DiscoverBrowseTab
import com.weiboreopen.app.ui.discover.DiscoverLists
import com.weiboreopen.app.ui.discover.DiscoverScreen
import com.weiboreopen.app.ui.discover.DiscoverUiState
import com.weiboreopen.app.ui.discover.HotTopicRow
import com.weiboreopen.app.ui.discover.SearchResultTab
import com.weiboreopen.app.ui.discover.searchReveal
import com.weiboreopen.app.ui.profile.ProfileAction
import com.weiboreopen.app.ui.profile.ProfileDetailsUiState
import com.weiboreopen.app.ui.profile.ProfileScreen
import com.weiboreopen.app.ui.profile.ProfileSearchPager
import com.weiboreopen.app.ui.profile.ProfileTab
import com.weiboreopen.app.ui.profile.ProfileTimelineUiState
import com.weiboreopen.app.ui.profile.ProfileUiState
import com.weiboreopen.app.ui.profile.UserProfileUi
import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.Author
import com.weiboreopen.core.Status
import com.weiboreopen.core.UserGender
import com.weiboreopen.core.UserProfile
import com.weiboreopen.core.UserProfileDetail
import com.weiboreopen.core.UserTimelineFilter
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.WeiboWriteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@Suppress("LongParameterList") // Root router dispatches tabs and full-screen secondary routes.
@Composable
internal fun AppContent(
    page: AppPage?,
    tab: HomeTab,
    state: M0State,
    homeRetapTick: FeedRetap,
    navigate: (AppPage) -> Unit,
    back: () -> Unit,
    onSettings: () -> Unit,
    onBackHome: () -> Unit = {},
    onBackProfile: () -> Unit = onBackHome,
) {
    val canFetch = state.canReadTimeline
    if (page == null) {
        HomeTabContent(tab, state, canFetch, homeRetapTick, navigate, onSettings, onBackHome, onBackProfile)
    } else {
        SecondaryPageContent(page, state, canFetch, navigate, back)
    }
}

@Suppress("LongParameterList")
@Composable
private fun HomeTabContent(
    tab: HomeTab,
    state: M0State,
    canFetch: Boolean,
    homeRetapTick: FeedRetap,
    navigate: (AppPage) -> Unit,
    onSettings: () -> Unit,
    onBackHome: () -> Unit,
    onBackProfile: () -> Unit,
) {
    when (tab) {
        HomeTab.Feed -> TimelineScreen(canFetch, homeRetapTick = homeRetapTick)
        HomeTab.Messages -> MessagesPane(canFetch, retapTick = homeRetapTick)
        HomeTab.Discover -> DiscoverPane(canFetch, retapTick = homeRetapTick)
        HomeTab.Profile -> ProfilePane(null, state.online, canFetch, onSettings, onBack = onBackProfile)
        HomeTab.Settings -> SettingsPane(state, onBack = onBackHome, navigate = navigate)
    }
}

@Composable
private fun SecondaryPageContent(
    page: AppPage,
    state: M0State,
    canFetch: Boolean,
    navigate: (AppPage) -> Unit,
    back: () -> Unit,
) {
    if (page is AppPage.Detail) return
    if (page == AppPage.GroupManager) {
        GroupManagePane(back)
        return
    }
    key(page) {
        val reveal = (page as? AppPage.Search)?.topic == ""
        ParallaxSwipeBackContainer(
            onBack = back,
            modifier = if (reveal) Modifier.searchReveal() else Modifier,
            options = SwipeBackOptions(animateEnter = !reveal),
        ) { exit ->
            when (page) {
                is AppPage.Detail, AppPage.GroupManager -> Unit
                is AppPage.Profile -> ProfilePane(page, state.online, canFetch, exit, onBack = exit)
                is AppPage.Search -> DiscoverPane(canFetch, page, onBack = exit)
                is AppPage.DirectChat -> DirectChatPane(page.peer, page.fallbackSummary, exit)
                is AppPage.Relations -> RelationsPane(page.uid, page.followers, exit)
                AppPage.DraftBox -> DraftBoxPane(exit)
                AppPage.BrowseHistory -> BrowseHistoryPane(exit)
                AppPage.Saved -> MyInteractionsPane(exit, state.online, canFetch)
                AppPage.AccountManager -> AccountManagePane(state, navigate, exit)
                is AppPage.Login -> LoginPage(page.addAccount, state, exit)
            }
        }
    }
}

@Composable
private fun LoginPage(
    addAccount: Boolean,
    state: M0State,
    back: () -> Unit,
) {
    val app = LocalAppWorkspace.current
    if (app.model.isFixtureAccountTrial) return
    LoginScreen(
        loggedIn = state.loggedIn && !addAccount,
        busy = state.busy,
        message = state.message,
        onSession = { session -> app.model.saveSession(session, addNewAccount = addAccount) },
        title = if (addAccount) "添加账号" else "官方登录",
        onFinished = back,
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun AppSecondary(
    title: String,
    back: () -> Unit,
    actions: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().background(colors.surface).padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            com.weiboreopen.app.ui.components
                .SocialIconButton(
                    com.weiboreopen.app.ui.components.SocialGlyph.Back,
                    back,
                    tint = colors.textPrimary,
                )
            Text(
                title,
                style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
            )
            if (actions != null) {
                Spacer(Modifier.weight(1f))
                actions()
            }
        }
        WeiboHairlineDivider()
        Box(Modifier.weight(1f)) { content() }
    }
}

// Keep loaded results and LazyListStates across tab changes, without starting observers before first entry.
internal val LocalHomeDiscovery = staticCompositionLocalOf<Lazy<DiscoveryState>?> { null }

@Composable
internal fun rememberHomeDiscovery(app: AppWorkspace): Lazy<DiscoveryState> {
    val scope = rememberSourceScope(app)
    return remember(app, scope) { lazy { DiscoveryState(app, scope) } }
}

@Composable
private fun DiscoverPane(
    canFetch: Boolean,
    route: AppPage.Search? = null,
    onBack: (() -> Unit)? = null,
    retapTick: FeedRetap = FeedRetap(),
) {
    val app = LocalAppWorkspace.current
    val owner =
        if (route == null) {
            (LocalHomeDiscovery.current ?: rememberHomeDiscovery(app)).value
        } else {
            remember(app, route.entryId) {
                app.searchPages.getOrPut(route) {
                    val parent = app.scope.coroutineContext
                    DiscoveryState(app, CoroutineScope(parent + SupervisorJob(parent[Job])))
                }
            }
        }
    val initialQuery = route?.topic
    val prefs by app.model.readerPreferences.collectAsState()
    val hideBrowse = prefs.hideSearchHotTopics && initialQuery != null
    val searchHistoryFlow = remember(app) { app.repository.observeSearchHistory() }
    val history by searchHistoryFlow.collectAsState(initial = emptyList())
    val active = route != null || LocalHomePageActive.current
    if (canFetch && active) LoadDiscovery(owner, initialQuery, hideBrowse)
    var handledRetap by remember(owner) { mutableStateOf(retapTick.sequence) }
    LaunchedEffect(retapTick.sequence) {
        if (route == null && retapTick.sequence > handledRetap) {
            handledRetap = retapTick.sequence
            owner.onRetap(refresh = retapTick.refresh)
        }
    }
    if (canFetch) {
        val uiState =
            owner.state.copy(
                recentSearches = history.takeIf { prefs.recordSearchHistory }.orEmpty(),
                hideSearchHotTopics = hideBrowse,
            )
        key(app) { DiscoverScreen(uiState, owner::perform, owner.lists, onBack = onBack) }
    } else {
        Column {
            if (onBack != null) {
                SocialIconButton(SocialGlyph.Back, onBack)
            }
            WeiboEmptyState("登录后可以浏览热搜和搜索微博")
        }
    }
}

@Composable
private fun LoadDiscovery(
    owner: DiscoveryState,
    initialQuery: String?,
    hideBrowse: Boolean,
) {
    if (initialQuery == null || initialQuery.isNotBlank()) {
        LaunchedEffect(owner) { owner.ensureLoaded(initialQuery) }
    }
    val ready = initialQuery.isNullOrBlank() || owner.state.submittedQuery != null
    val showRanking = initialQuery != null && !hideBrowse && ready
    if (showRanking && owner.state.isBrowsing) {
        LaunchedEffect(owner) {
            if (owner.state.hotTopics.isEmpty() && owner.state.hotError == null) {
                owner.perform(DiscoverAction.RefreshHot)
            }
        }
    }
}

internal class DiscoveryState(
    private val app: AppWorkspace,
    private val scope: CoroutineScope,
    private val writeFollow: suspend (String, Boolean) -> WeiboWriteResult = app.repository::setFollow,
) {
    var state by mutableStateOf(DiscoverUiState())
        private set
    private val topicsLoad = LoadSlot()
    private val feedLoad = LoadSlot()
    private val postsLoad = LoadSlot()
    private val usersLoad = LoadSlot()
    private var searchJob: Job? = null
    private var userSearchJob: Job? = null
    private var searchRevision = 0L
    private val pendingFollows = mutableSetOf<String>()
    private var initialized = false
    private val browsePositions = DiscoverBrowsePositions()
    private val browsePosition get() = browsePositions[state.browseTab]
    private var postPosition by mutableStateOf(LazyListState())
    private var userPosition by mutableStateOf(LazyListState())
    private var searchBatch by mutableStateOf<CardBatch<List<Status>>?>(null)
    private var hotBatch by mutableStateOf<CardBatch<List<Status>>?>(null)

    val lists: DiscoverLists
        get() =
            DiscoverLists(
                browsePosition,
                postPosition,
                userPosition,
                searchBatch
                    ?.takeIf { it.data == state.searchResults }
                    ?.cards
                    ?.values
                    ?.toList()
                    .orEmpty(),
                hotBatch
                    ?.takeIf { it.data == state.hotFeed }
                    ?.cards
                    ?.values
                    ?.toList()
                    .orEmpty(),
                browsePositions = browsePositions,
            )

    init {
        scope.launch { app.observeCards(snapshotFlow { state.searchResults }) { it }.collect { searchBatch = it } }
        scope.launch { app.observeCards(snapshotFlow { state.hotFeed }) { it }.collect { hotBatch = it } }
    }

    fun ensureLoaded(initialQuery: String?) {
        if (initialized) return
        initialized = true
        if (initialQuery.isNullOrBlank()) scope.launch { hot() } else search(initialQuery)
    }

    fun close() = scope.cancel()

    suspend fun onRetap(refresh: Boolean) {
        val activeList =
            if (state.query.isBlank()) {
                browsePosition
            } else if (state.searchTab == SearchResultTab.Users) {
                userPosition
            } else {
                postPosition
            }
        if (activeList.layoutInfo.totalItemsCount > 0) activeList.animateScrollToItem(0)
        if (refresh && state.query.isBlank()) {
            if (state.browseTab == DiscoverBrowseTab.HotTopics) hot() else hotFeed()
        }
    }

    fun perform(action: DiscoverAction) {
        when (action) {
            is DiscoverAction.ChangeQuery -> state = state.copy(query = action.query)
            is DiscoverAction.SubmitSearch -> search(action.query)
            DiscoverAction.ClearRecent -> scope.launch { app.repository.clearSearchHistory() }
            is DiscoverAction.DeleteRecent -> scope.launch { app.repository.deleteSearchHistory(action.query) }
            DiscoverAction.RefreshHot -> scope.launch { hot() }
            else -> performTabOrUser(action)
        }
    }

    private fun performTabOrUser(action: DiscoverAction) {
        when (action) {
            is DiscoverAction.SelectBrowseTab -> {
                state = state.copy(browseTab = action.tab)
                if (action.tab == DiscoverBrowseTab.HotFeed && !state.hotFeedAttempted) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { hotFeed() }
                }
            }
            DiscoverAction.RefreshHotFeed -> scope.launch { hotFeed() }
            is DiscoverAction.SelectSearchTab -> {
                state = state.copy(searchTab = action.tab)
                state.visibleSearchQuery?.let(::loadSelectedSearch)
            }
            is DiscoverAction.OpenUser -> if (action.uid.isNotBlank()) app.navigate(AppPage.Profile(action.uid))
            is DiscoverAction.ToggleFollowUser -> toggleFollow(action.uid, action.follow)
            else -> Unit
        }
    }

    suspend fun hot() {
        topicsLoad.run(
            fetch = {
                state = state.copy(hotLoading = true, hotError = null)
                app.repository.hotSearch()
            },
            finish = { state = state.copy(hotLoading = false) },
        ) { result ->
            state =
                when (result) {
                    is WeiboResult.Success ->
                        state.copy(
                            hotTopics =
                                result.value.map {
                                    HotTopicRow.fromHeat(it.rank, it.word, it.rawNum, it.labelName)
                                },
                        )
                    is WeiboResult.Failure -> state.copy(hotError = "暂时无法读取热搜")
                }
        }
    }

    suspend fun hotFeed() {
        feedLoad.run(
            fetch = {
                state = state.copy(hotFeedAttempted = true, hotFeedLoading = true, hotFeedError = null)
                app.repository.hotFeed()
            },
            finish = { state = state.copy(hotFeedLoading = false) },
        ) { result ->
            state =
                when (result) {
                    is WeiboResult.Success -> {
                        state.copy(hotFeed = result.value.visiblePosts)
                    }
                    is WeiboResult.Failure -> state.copy(hotFeedError = "暂时无法读取热门动态")
                }
        }
    }

    fun search(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        searchJob?.cancel()
        userSearchJob?.cancel()
        searchRevision++
        searchJob = null
        userSearchJob = null
        postPosition = LazyListState()
        userPosition = LazyListState()
        state = state.beginSearch(trimmed)
        if (app.model.readerPreferences.value.recordSearchHistory) {
            scope.launch { app.repository.recordSearchHistory(trimmed) }
        }
        loadSelectedSearch(trimmed)
    }

    private fun loadSelectedSearch(query: String) {
        when (state.searchTab) {
            SearchResultTab.Users -> if (userSearchJob == null) searchUsers(query)
            SearchResultTab.Posts -> if (searchJob == null) searchPosts(query)
        }
    }

    private fun searchPosts(query: String) {
        state = state.copy(searching = true, searchError = null)
        searchJob =
            postsLoad.launchIn(
                scope,
                fetch = { app.repository.search(query) },
                finish = { state = state.copy(searching = false) },
            ) { result ->
                state =
                    when (result) {
                        is WeiboResult.Success -> state.copy(searchResults = result.value.visiblePosts)
                        is WeiboResult.Failure ->
                            state.copy(
                                searchError = "搜索失败，请重试",
                                searchNeedsVerification =
                                    state.searchNeedsVerification || result.result is ApiResult.SessionChallenge,
                            )
                    }
            }
    }

    private fun searchUsers(query: String) {
        state = state.copy(usersSearching = true, usersError = null)
        userSearchJob =
            usersLoad.launchIn(
                scope,
                fetch = { app.repository.searchUsers(query) },
                finish = { state = state.copy(usersSearching = false) },
            ) { result ->
                state =
                    when (result) {
                        is WeiboResult.Success -> state.copy(userResults = result.value.users)
                        is WeiboResult.Failure ->
                            state.copy(
                                usersError = "用户搜索失败，请重试",
                                searchNeedsVerification =
                                    state.searchNeedsVerification || result.result is ApiResult.SessionChallenge,
                            )
                    }
            }
    }

    private fun toggleFollow(
        uid: String,
        follow: Boolean,
    ) {
        val before = state.visibleUsers.firstOrNull { it.id == uid }?.following ?: return
        if (before == follow || !pendingFollows.add(uid)) return
        val revision = searchRevision
        updateFollowRow(uid, follow)
        scope.launch {
            try {
                val result = writeFollow(uid, follow)
                if (result.success) {
                    app.confirmRelationFollow(uid, follow)
                } else if (revision == searchRevision) {
                    updateFollowRow(uid, before)
                    app.notice(result.userFailureMessage("关注状态更新失败，请重试"))
                }
            } finally {
                pendingFollows.remove(uid)
            }
        }
    }

    private fun updateFollowRow(
        uid: String,
        following: Boolean,
    ) {
        val updated = state.userResults.map { if (it.id == uid) it.copy(following = following) else it }
        state = state.copy(userResults = updated)
    }
}

@Composable
private fun ProfilePane(
    route: AppPage.Profile?,
    online: Boolean,
    canFetch: Boolean,
    onSettings: () -> Unit,
    onBack: () -> Unit,
) {
    val app = LocalAppWorkspace.current
    val scope = rememberSourceScope(app)
    val owner =
        if (route == null) {
            remember(app, scope) { ProfileState(app, scope, null, online) }
        } else {
            app.profilePages.getOrPut(route) {
                val parent = app.scope.coroutineContext
                ProfileState(app, CoroutineScope(parent + SupervisorJob(parent[Job])), route.uid, online)
            }
        }
    LaunchedEffect(owner, canFetch, app.publishedCount) {
        if (canFetch) owner.ensureLoaded(app.publishedCount)
    }
    val topBarTitle = if (route == null) HomeTab.Profile.label else "用户主页"
    val profile = owner.state.profile
    val profileId = profile?.id
    val isBlocked = profileId != null && app.isUserBlocked(profileId, profile.isBlocked)
    val updatingBlock = profileId != null && profileId in app.pendingBlocks
    val topBarActions = profileTopBarActions(route, owner, isBlocked, updatingBlock)
    if (canFetch) {
        val uiState =
            owner.renderedState().copy(
                isSpecialFollow =
                    profileId != null && app.isSpecialFollow(profileId, profile.isSpecialFollow),
                inProfileSearchQuery = owner.search.query,
                inProfileSearch = owner.search.timeline,
                isBlocked = isBlocked,
                updatingBlock = updatingBlock,
            )
        key(app) {
            ProfileScreen(
                state = uiState,
                onAction = { action ->
                    if (action == ProfileAction.OpenSettings) onSettings() else owner.perform(action)
                },
                imageLoader = app.model.images,
                topBarTitle = topBarTitle,
                onBack = onBack,
                topBarActions = topBarActions,
            )
        }
    } else {
        AppSecondary(topBarTitle, onBack, actions = topBarActions) {
            WeiboEmptyState("登录后可以查看个人主页和收藏")
        }
    }
}

private fun profileTopBarActions(
    route: AppPage.Profile?,
    owner: ProfileState,
    isBlocked: Boolean,
    updatingBlock: Boolean,
): (@Composable () -> Unit)? =
    route?.let {
        {
            val profile = owner.state.profile
            ProfileShareMenu(
                uid = it.uid,
                displayName = profile?.name,
                canBlock = profile != null && !profile.isSelf,
                isBlocked = isBlocked,
                updatingBlock = updatingBlock,
                onSetBlocked = { blocked -> owner.perform(ProfileAction.SetBlocked(it.uid, blocked)) },
            )
        }
    }

internal class ProfileState(
    private val app: AppWorkspace,
    private val scope: CoroutineScope,
    private val requestedUid: String?,
    private val online: Boolean,
) {
    var state by mutableStateOf(ProfileUiState(tab = ProfileTab.Posts, profileLoading = true))
        private set
    private val pages = ProfileTab.entries.associateWith { PageState() }
    private val pageLoads = ProfileTab.entries.associateWith { LoadSlot() }
    private var uid: String? = null

    fun renderedState(): ProfileUiState {
        val self = state.profile?.isSelf == true

        fun project(tab: ProfileTab): ProfileTimelineUiState {
            val timeline = state.timeline(tab)
            val action = tab.viewerAction(self) ?: return timeline
            return timeline.copy(items = app.collectionRows(timeline.items, action))
        }

        return state.copy(favorites = project(ProfileTab.Favorites), liked = project(ProfileTab.Liked))
    }

    val search = ProfileSearchPager(scope, app.repository::searchUserStatuses)

    private var loadedAt: Int? = null

    fun ensureLoaded(publishedCount: Int) {
        if (loadedAt == publishedCount) return
        loadedAt = publishedCount
        scope.launch { load() }
    }

    fun close() = scope.cancel()

    fun perform(action: ProfileAction) {
        when (action) {
            ProfileAction.RetryProfile -> scope.launch { load() }
            is ProfileAction.SelectTab -> {
                state = state.copy(tab = action.tab)
                if (!pages.getValue(action.tab).loaded) scope.launch { loadPage(action.tab, 1) }
            }
            is ProfileAction.LoadMore ->
                pages.getValue(action.tab).loadMorePage()?.let { page -> scope.launch { loadPage(action.tab, page) } }
            is ProfileAction.RetryTimeline ->
                pages.getValue(action.tab).failedPage?.let { page -> scope.launch { loadPage(action.tab, page) } }
            is ProfileAction.SetFollowing -> scope.launch { follow(action) }
            ProfileAction.OpenDetails -> openDetails()
            ProfileAction.DismissDetails -> state = state.copy(details = state.details.copy(open = false))
            ProfileAction.RetryDetails -> scope.launch { loadDetails(force = true) }
            is ProfileAction.OpenDirectMessage -> app.navigate(AppPage.DirectChat(action.profile.asAuthor(), null))
            else -> performProfileExtras(action)
        }
    }

    private fun performProfileExtras(action: ProfileAction) {
        when (action) {
            is ProfileAction.OpenFollowing -> app.navigate(AppPage.Relations(action.userId, followers = false))
            is ProfileAction.OpenFollowers -> app.navigate(AppPage.Relations(action.userId, followers = true))
            ProfileAction.OpenGroupManager -> app.navigate(AppPage.GroupManager)
            is ProfileAction.ToggleSpecialFollow -> toggleSpecial(action.userId, action.enabled)
            is ProfileAction.SetBlocked -> app.setUserBlocked(action.userId, state.profile?.name, action.blocked)
            is ProfileAction.SearchUserPosts -> {
                if (state.profile?.id == action.userId) search.submit(action.userId, action.query)
            }
            ProfileAction.ClearUserSearch -> search.clear()
            ProfileAction.LoadMoreSearch -> search.loadMore()
            is ProfileAction.OpenAlbumPicture -> app.media = MediaPage.Images(action.pictures, action.index)
            else -> Unit
        }
    }

    private fun openDetails() {
        val details = state.details
        state = state.copy(details = details.copy(open = true))
        if (!details.loaded && !details.loading) scope.launch { loadDetails(force = false) }
    }

    private suspend fun loadDetails(force: Boolean) {
        val target = state.profile?.id ?: uid
        val current = state.details
        val shouldFetch = target != null && (force || (!current.loaded && !current.loading))
        if (!shouldFetch) return
        val id = requireNotNull(target)
        detailsLoad.run(
            fetch = {
                state = state.copy(details = current.copy(loading = true, error = null))
                app.repository.userProfileDetail(id)
            },
            finish = { state = state.copy(details = state.details.copy(loading = false)) },
            replace = force,
        ) { result -> state = state.withProfileDetailResult(id, result) }
    }

    private val headerLoad = LoadSlot()
    private val detailsLoad = LoadSlot()

    private suspend fun load() {
        var refreshTimeline = false
        headerLoad.run(
            fetch = {
                state = state.copy(profileLoading = true, profileError = null, details = ProfileDetailsUiState())
                val target = requestedUid ?: resolveOwnUid()
                val result = target?.let { app.repository.userProfile(it) }
                val user = (result as? WeiboResult.Success)?.value
                val self = if (requestedUid == null || user == null) target else resolveOwnUid()
                Triple(target, user, self)
            },
            finish = { state = state.copy(profileLoading = false) },
            replace = true,
        ) { (target, user, self) ->
            uid = target
            if (user == null) {
                state = state.copy(profileError = "暂时无法读取个人主页")
            } else {
                val isSelf = user.id == self
                if (isSelf) {
                    app.model.syncActiveAccountProfile(app.source, user.id, user.name, user.avatar)
                } else {
                    app.syncObservedProfileSpecialFollow(user.id, user.following, user.specialFollow)
                    app.syncObservedProfileBlock(user.id, user.blocked)
                }
                state = state.copy(profile = user.toUi(isSelf))
            }
            refreshTimeline = state.profile != null
        }
        if (refreshTimeline) loadPage(state.visibleTab, 1)
    }

    private suspend fun resolveOwnUid(): String? {
        app.ownUid?.let { return it }
        return if (online) (app.source.api.currentUserId() as? WeiboResult.Success)?.value else FIXTURE_PROFILE_UID
    }

    private suspend fun loadPage(
        tab: ProfileTab,
        page: Int,
    ) {
        val target = uid?.takeIf { tab in state.visibleTabs } ?: return
        val previous = state.timeline(tab)
        val pager = pages.getValue(tab)
        pageLoads.getValue(tab).run(
            fetch = {
                update(tab, previous.copy(loading = true, error = null))
                fetchTabPage(tab, target, page)
            },
            finish = { update(tab, state.timeline(tab).copy(loading = false)) },
            replace = page == 1,
        ) { result ->
            when (result) {
                is WeiboResult.Success -> {
                    val items = result.value.visiblePosts.filter { tab != ProfileTab.Media || it.media.isNotEmpty() }
                    pager.onSuccess(page, result.value)
                    update(
                        tab,
                        ProfileTimelineUiState(
                            items = if (page == 1) items else (previous.items + items).distinctBy { it.id },
                            hasMore = pager.nextPage != null,
                        ),
                    )
                }
                is WeiboResult.Failure -> {
                    pager.onFailure(page)
                    update(tab, previous.copy(loading = false, error = "暂时无法读取微博"))
                }
            }
        }
    }

    private suspend fun fetchTabPage(
        tab: ProfileTab,
        target: String,
        page: Int,
    ) = when (tab) {
        ProfileTab.Favorites -> app.repository.favorites(page)
        ProfileTab.Liked -> app.repository.userLikedStatuses(target, page)
        ProfileTab.Posts -> app.repository.userTimeline(target, page, feature = UserTimelineFilter.All)
        ProfileTab.Original -> app.repository.userTimeline(target, page, feature = UserTimelineFilter.Original)
        ProfileTab.Media -> app.repository.userTimeline(target, page, feature = UserTimelineFilter.Images)
        ProfileTab.Videos -> app.repository.userTimeline(target, page, feature = UserTimelineFilter.Videos)
    }

    private fun update(
        tab: ProfileTab,
        timeline: ProfileTimelineUiState,
    ) {
        state =
            when (tab) {
                ProfileTab.Posts -> state.copy(posts = timeline)
                ProfileTab.Favorites -> state.copy(favorites = timeline)
                ProfileTab.Media -> state.copy(media = timeline)
                ProfileTab.Original -> state.copy(original = timeline)
                ProfileTab.Videos -> state.copy(videos = timeline)
                ProfileTab.Liked -> state.copy(liked = timeline)
            }
    }

    private fun updateProfile(
        targetUid: String,
        transform: (UserProfileUi) -> UserProfileUi,
    ) {
        val current = state.profile ?: return
        if (current.id == targetUid) state = state.copy(profile = transform(current))
    }

    fun confirmedFollow(
        targetUid: String,
        following: Boolean,
    ) {
        updateProfile(targetUid) {
            it.copy(isFollowing = following, isSpecialFollow = if (following) it.isSpecialFollow else false)
        }
    }

    fun confirmedSpecialFollow(
        targetUid: String,
        enabled: Boolean,
    ) {
        updateProfile(targetUid) { it.copy(isSpecialFollow = enabled) }
    }

    fun confirmedBlock(
        targetUid: String,
        blocked: Boolean,
    ) {
        updateProfile(targetUid) {
            it.copy(
                isBlocked = blocked,
                isFollowing = if (blocked) false else it.isFollowing,
                isSpecialFollow = if (blocked) false else it.isSpecialFollow,
            )
        }
    }

    private suspend fun follow(action: ProfileAction.SetFollowing) {
        val previous = state.profile ?: return
        if (state.updatingFollow) return
        state = state.copy(profile = previous.copy(isFollowing = action.following), updatingFollow = true)
        val result = app.repository.setFollow(action.userId, action.following)
        if (!result.success) {
            state = state.copy(profile = previous)
            app.notice(result.userFailureMessage("关注状态更新失败，请重试"))
        } else {
            app.confirmRelationFollow(action.userId, action.following)
        }
        state = state.copy(updatingFollow = false)
    }

    private fun toggleSpecial(
        userId: String,
        enabled: Boolean,
    ) {
        app.setSpecialFollow(userId, enabled)
    }
}

internal const val FIXTURE_PROFILE_UID = "6005"

private fun UserProfileUi.asAuthor(): Author =
    Author(
        id = id,
        name = name,
        avatar = avatarUrl,
        verified = verified,
        verificationType = verificationType,
    )

private fun ProfileUiState.withProfileDetailResult(
    target: String,
    result: WeiboResult<UserProfileDetail>,
): ProfileUiState {
    val activeProfile = profile
    if (activeProfile != null && activeProfile.id != target) return this
    return when (result) {
        is WeiboResult.Success -> {
            val detail = result.value
            val mergedProfile =
                activeProfile
                    ?.takeIf { it.gender == UserGender.Unknown && detail.gender != UserGender.Unknown }
                    ?.copy(gender = detail.gender)
            copy(
                profile = mergedProfile ?: activeProfile,
                details = details.copy(loading = false, loaded = true, error = null, detail = detail),
            )
        }
        is WeiboResult.Failure -> {
            val message =
                if (result.result is ApiResult.SessionChallenge) "登录状态已过期，请重新验证" else "其余资料加载失败"
            copy(details = details.copy(loading = false, error = message))
        }
    }
}

internal fun UserProfile.toUi(isSelf: Boolean) =
    UserProfileUi(
        id = id,
        name = name,
        avatarUrl = avatar,
        bio = description,
        verifiedReason = verifiedReason,
        followersCount = followersCount,
        followingCount = friendsCount.toLong(),
        postsCount = statusesCount.toLong(),
        isSelf = isSelf,
        isFollowing = following,
        followsMe = followMe,
        verified = verified,
        verificationType = verificationType,
        coverUrl = coverUrl,
        location = location,
        gender = gender,
        remark = remark,
        isSpecialFollow = specialFollow,
        isBlocked = blocked,
    )
