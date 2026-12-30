@file:Suppress("TooManyFunctions") // Workspace file groups host state and card mapping helpers.

package com.weiboreopen.app

import android.content.Context
import android.content.Intent
import android.util.LruCache
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.core.net.toUri
import com.weiboreopen.app.media.MediaPreviewMetadata
import com.weiboreopen.app.ui.components.RichTextActions
import com.weiboreopen.app.ui.components.StatusAction
import com.weiboreopen.app.ui.components.StatusCard
import com.weiboreopen.app.ui.components.StatusCardActions
import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.app.ui.components.StatusEngagement
import com.weiboreopen.app.ui.components.StatusQuote
import com.weiboreopen.app.ui.components.StatusRemoval
import com.weiboreopen.app.ui.components.offerStatusUndo
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.app.ui.settings.normalizeMuteRulePattern
import com.weiboreopen.core.BrowseHistoryItem
import com.weiboreopen.core.Comment
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.Emoji
import com.weiboreopen.core.FeedGroup
import com.weiboreopen.core.NetworkQualityAdvisor
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.RichText
import com.weiboreopen.core.Status
import com.weiboreopen.core.UnreadSummary
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.WeiboShortLinkResolver
import com.weiboreopen.core.engine.FeedReadAnchor
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleType
import com.weiboreopen.core.extractWeiboStatusId
import com.weiboreopen.core.isWeiboShortLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.Normalizer
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val CARD_CACHE_SIZE = 256
private const val MILLIS_PER_SECOND = 1_000L
private const val MAX_MENTION_SUGGESTIONS = 12

internal val LocalAppWorkspace = staticCompositionLocalOf<AppWorkspace> { error("Missing app workspace") }

internal sealed interface MediaPage {
    data class Images(
        val pictures: List<PostMedia.Picture>,
        val index: Int,
        val owningPostId: String? = null,
    ) : MediaPage

    data class Videos(
        val post: Status,
        val index: Int,
    ) : MediaPage
}

@Immutable
internal data class PreparedStatusCard(
    val post: Status,
    val item: StatusCardItem,
)

internal data class CardBatch<T>(
    val data: T,
    val cards: Map<String, PreparedStatusCard>,
)

internal data class WorkspaceSnapshots(
    val groupLayout: GroupLayout,
    val createdGroups: Set<String>,
    val messageRead: JSONObject,
    val messageFilter: Set<String>,
) {
    companion object {
        suspend fun load(
            context: Context,
            model: WeiboAppViewModel,
            source: AppSource,
        ): WorkspaceSnapshots {
            val preferences = model.startupTrial.preferenceContext(context)
            return WorkspaceSnapshots(
                GroupLayoutStore.loadSnapshot(preferences, source.accountScope),
                GroupCreationStore.loadSnapshot(preferences, source.accountScope),
                LocalMessageReadState.loadSnapshot(preferences, source.messageReadScope),
                LocalStatusMessageFilter.loadSnapshot(preferences, source.accountScope),
            )
        }
    }
}

@Suppress("LongParameterList") // Workspace bundles activity callbacks and shared app-level dependencies.
internal class AppWorkspace(
    val source: AppSource,
    val model: WeiboAppViewModel,
    val snackbar: SnackbarHostState,
    val context: Context,
    snapshots: WorkspaceSnapshots? = null,
    navigateTo: (AppPage) -> Unit,
) {
    val repository get() = source.repository
    val scope get() = source.scope
    var captureFeedDeparture: (() -> FeedReturnPosition?)? = null
    var pendingFeedReturn: FeedReturnPosition? = null
    var hideUndoPosition: HideUndoPosition? = null
    val navigate: (AppPage) -> Unit = { target ->
        if (target !is AppPage.Detail) captureFeedDeparture?.let { pendingFeedReturn = it() }
        navigateTo(target)
    }
    val readStatusIdsFlow: Flow<Set<String>> = repository.observeReadStatusIds()
    val draftsFlow: Flow<List<DraftPost>> = repository.observeDrafts()
    val browseHistoryFlow: Flow<List<BrowseHistoryItem>> = repository.observeBrowseHistory()
    var drawerOpen by mutableStateOf(false)
    var accountSwitcherOpen by mutableStateOf(false)
    var groupPickerOpen by mutableStateOf(false)
    var drawerProfile by mutableStateOf<com.weiboreopen.core.UserProfile?>(null)
    private val groupSelection = FeedGroupSelection()
    val selectedGroupId get() = groupSelection.id
    var dockVisible by mutableStateOf(true)
    private val preferenceContext = model.startupTrial.preferenceContext(context)
    private val groupLayoutStore = GroupLayoutStore(preferenceContext, source.accountScope, snapshots?.groupLayout)
    private val groupCreationStore =
        GroupCreationStore(preferenceContext, source.accountScope, snapshots?.createdGroups)
    var confirmedCreatedGroupIds by mutableStateOf(groupCreationStore.load())
        private set
    private var sourceGroups by mutableStateOf(emptyList<FeedGroup>())
    var groupLayout by mutableStateOf(groupLayoutStore.load())
        private set
    val groups get() = groupLayout.visible(sourceGroups)
    val managementGroups get() = groupLayout.ordered(sourceGroups)
    var loadedGroups by mutableStateOf(false)
        private set
    var groupLoading by mutableStateOf(false)
        private set
    var groupError by mutableStateOf<String?>(null)
        private set
    private val localMessageRead =
        if (snapshots == null) {
            LocalMessageReadState(preferenceContext, source.messageReadScope)
        } else {
            LocalMessageReadState(preferenceContext, source.messageReadScope, snapshots.messageRead)
        }
    val messageFilter =
        if (snapshots == null) {
            LocalStatusMessageFilter(preferenceContext, source.accountScope) { messageOwner?.exitMutedMode() }
        } else {
            LocalStatusMessageFilter(preferenceContext, source.accountScope, snapshots.messageFilter) {
                messageOwner?.exitMutedMode()
            }
        }
    var unreadSummary by mutableStateOf(UnreadSummary())
        private set

    fun acknowledgeMessages() {
        unreadSummary = localMessageRead.acknowledge()
    }

    fun invalidateDirectMessageObservation() = localMessageRead.invalidateDirectObservation()

    fun canAcknowledgeDirectMessages(threads: List<com.weiboreopen.core.DirectMessageThread>): Boolean =
        localMessageRead.canAcknowledgeDirectMessages(threads)

    fun acknowledgeDirectMessages(threads: List<com.weiboreopen.core.DirectMessageThread>): Boolean {
        if (!localMessageRead.acknowledgeDirectMessages(threads)) return false
        unreadSummary = localMessageRead.summary
        return true
    }

    fun observeMessageThreads(threads: List<com.weiboreopen.core.DirectMessageThread>) {
        localMessageRead.observe(threads)
        unreadSummary = localMessageRead.summary
    }

    fun acknowledgeMessageThread(
        peerId: String,
        history: List<com.weiboreopen.core.DirectMessageEntry>,
        fallbackThread: com.weiboreopen.core.DirectMessageThread? = null,
        serverConfirmedEmpty: Boolean = false,
    ) {
        unreadSummary = localMessageRead.acknowledgeThread(peerId, history, fallbackThread, serverConfirmedEmpty)
    }

    fun displayMessageThreads(threads: List<com.weiboreopen.core.DirectMessageThread>) =
        localMessageRead.visibleThreads(threads)

    val ownUid: String? get() = source.ownUid
    private var imagePage by mutableStateOf<MediaPage.Images?>(null)
    var media: MediaPage.Images?
        get() = imagePage
        set(value) {
            if (value != null) VideoSessions.closeFor(model)
            imagePage = value
        }
    var keywordPost by mutableStateOf<Status?>(null)
    var moreSheetPost by mutableStateOf<Status?>(null)
    var shareSheetPost by mutableStateOf<Status?>(null)
    var pendingEditHistoryStatusId by mutableStateOf<String?>(null)
    val publishedCount get() = source.editor.publishedCount
    val commentCount get() = source.editor.commentCount
    val recentEmoji = mutableStateListOf<String>()
    val pending = mutableStateMapOf<String, StatusRemoval>()
    val hidden = mutableStateMapOf<String, Boolean>()
    val localChanges = mutableStateMapOf<String, Status>()
    private val confirmedEngagement = mutableStateMapOf<Pair<String, StatusAction>, Boolean>()
    val specialFollows = mutableStateMapOf<String, Boolean>()
    internal val pendingSpecialFollows = mutableSetOf<String>()
    val blockedUsers = mutableStateMapOf<String, Boolean>()
    internal val pendingBlocks = mutableStateMapOf<String, Boolean>()
    private val engagementWrites = mutableSetOf<Pair<String, StatusAction>>()
    private var reflectedPublications = 0
    val cardItems = LruCache<Pair<Status, EmojiCatalog?>, StatusCardItem>(CARD_CACHE_SIZE)
    val timelineText = LruCache<TimelineTextKey, TimelineTextState>(CARD_CACHE_SIZE)
    val positions = mutableMapOf<String, LazyListState>()
    val relationLists = mutableMapOf<AppPage.Relations, RelationListOwner>()
    val detailPages = IdentityHashMap<AppPage.Detail, DetailState>()
    val searchPages = IdentityHashMap<AppPage.Search, DiscoveryState>()
    val profilePages = IdentityHashMap<AppPage.Profile, ProfileState>()
    val messagePage: MessagesStateOwner
        get() = messageOwner ?: createMessagePage().also { messageOwner = it }
    private var messageOwner: MessagesStateOwner? = null
    val restoredFeeds = mutableSetOf<String>()
    private val visitedFeeds = mutableSetOf<String>()
    private val authors = ConcurrentHashMap<String, String>()
    private val shortLinkResolver = WeiboShortLinkResolver(source.api.loopbackOrigin)
    private var pendingLinkJob: Job? = null

    fun confirmRelationFollow(
        uid: String,
        following: Boolean,
    ) {
        if (!following) specialFollows[uid] = false
        relationLists.values.forEach { it.confirmedFollow(uid, following) }
        profilePages.values.forEach { it.confirmedFollow(uid, following) }
    }

    private fun createMessagePage(): MessagesStateOwner {
        val parent = scope.coroutineContext
        return MessagesStateOwner(this, CoroutineScope(parent + SupervisorJob(parent[Job])))
    }

    fun resetMessageTabNavigation() {
        messageOwner?.resetTabNavigation()
    }

    internal fun activeMessagePageOrNull(): MessagesStateOwner? = messageOwner

    fun closeMessagePage() {
        messageOwner?.close()
        messageOwner = null
    }

    fun removePage(
        page: AppPage,
        remaining: List<AppPage>,
    ) {
        when (page) {
            is AppPage.Relations -> if (page !in remaining) relationLists.remove(page)
            is AppPage.Detail -> detailPages.remove(page)?.close()
            is AppPage.Search -> searchPages.remove(page)?.close()
            is AppPage.Profile -> profilePages.remove(page)?.close()
            else -> Unit
        }
    }

    fun clear() {
        pendingLinkJob?.cancel()
        pendingLinkJob = null
        moreSheetPost = null
        shareSheetPost = null
        localChanges.clear()
        confirmedEngagement.clear()
        hidden.clear()
        pending.clear()
        specialFollows.clear()
        pendingSpecialFollows.clear()
        blockedUsers.clear()
        pendingBlocks.clear()
        engagementWrites.clear()
        cardItems.evictAll()
        timelineText.evictAll()
        authors.clear()
        relationLists.clear()
        detailPages.values.forEach(DetailState::close)
        detailPages.clear()
        searchPages.values.forEach(DiscoveryState::close)
        searchPages.clear()
        profilePages.values.forEach(ProfileState::close)
        profilePages.clear()
        closeMessagePage()
    }

    fun knownAuthorNames(): List<String> = authors.keys.toList().take(MAX_MENTION_SUGGESTIONS)

    fun <T> observeCards(
        data: Flow<T>,
        posts: (T) -> List<Status>,
    ): Flow<CardBatch<T>> {
        val emojisFlow =
            if (model.source.value === source) {
                model.emojis.filter { it?.source === source }
            } else {
                source.repository.observeEmojis().map { EmojiCatalog(source, it) }
            }
        return combine(data, emojisFlow) { value, catalog -> value to catalog }
            .map { (value, catalog) ->
                val cards =
                    posts(value).distinctBy(Status::id).associate { post ->
                        rememberAuthor(post)
                        post.id to PreparedStatusCard(post, prepareCard(post, catalog))
                    }
                CardBatch(value, cards)
            }.flowOn(Dispatchers.Default)
    }

    suspend fun loadGroups() {
        if (loadedGroups) return
        refreshGroups()
    }

    private val groupsLoad = LoadSlot()

    suspend fun refreshGroups() {
        groupsLoad.run(
            fetch = {
                groupLoading = true
                groupError = null
                repository.groups()
            },
            finish = { groupLoading = false },
        ) { result ->
            when (result) {
                is WeiboResult.Success -> {
                    sourceGroups = visibleTimelineGroups(result.value)
                    retainAvailableGroup()
                }
                is WeiboResult.Failure -> groupError = "暂时无法读取微博分组"
            }
            loadedGroups = true
        }
    }

    suspend fun createConfirmedGroup(name: String): Boolean =
        when (val result = repository.createFriendGroup(name)) {
            is WeiboResult.Success -> {
                val id = result.value.id
                if ((id.toLongOrNull() ?: 0) > 0) updateCreationReceipts(confirmedCreatedGroupIds + id)
                true
            }
            is WeiboResult.Failure -> false
        }

    fun forgetCreatedGroup(id: String) {
        if (id in confirmedCreatedGroupIds) updateCreationReceipts(confirmedCreatedGroupIds - id)
    }

    private fun updateCreationReceipts(ids: Set<String>) {
        groupCreationStore.save(ids)
        confirmedCreatedGroupIds = ids
    }

    fun updateGroupLayout(layout: GroupLayout) {
        groupLayoutStore.save(layout)
        groupLayout = layout
        retainAvailableGroup()
    }

    private fun retainAvailableGroup() {
        groupSelection.retainAvailable(groups)
    }

    fun selectGroup(id: String?) {
        if (id != selectedGroupId) model.startupRefresh.cancel()
        groupSelection.select(id, model.readerPreferences.value.feedReading.refreshOnGroupSwitch)
    }

    fun consumeStartupRefresh(): Boolean = model.startupRefresh.consume(source)

    fun consumeGroupRefresh(id: String?) = groupSelection.consumeRefresh(id)

    suspend fun refreshUnread() {
        when (val result = repository.unreadSummary()) {
            is WeiboResult.Success -> unreadSummary = localMessageRead.observe(result.value)
            is WeiboResult.Failure -> Unit
        }
    }

    fun firstVisit(
        feedKey: String,
        empty: Boolean,
    ): Boolean = empty && visitedFeeds.add(feedKey)

    fun hasNewPublication(): Boolean {
        if (reflectedPublications == publishedCount) return false
        reflectedPublications = publishedCount
        return true
    }

    fun saveAnchor(anchor: FeedReadAnchor) {
        scope.launch { repository.saveReadAnchor(anchor.copy(updatedAtMs = System.currentTimeMillis())) }
    }

    fun notice(message: String) {
        snackbar.currentSnackbarData?.dismiss()
        scope.launch { snackbar.showSnackbar(message) }
    }

    fun cardActions(post: Status): StatusCardActions =
        StatusCardActions(
            text =
                RichTextActions(onTopicClick = {
                    navigate(AppPage.Search(it.trim('#')))
                }, onUserClick = { openAuthor(it, post) }, onUrlClick = ::openContentLink),
            onOpenDetail = { id -> post.find(id)?.let { navigate(AppPage.Detail(it)) } },
            onOpenImage = { id, index -> post.find(id)?.let { openImages(it, index) } },
            onOpenVideo = { id, index -> post.find(id)?.let { openVideo(it, index) } },
            onEngagement = { id, action -> post.find(id)?.let { engage(it, action) } },
            onRemovalRequested = { id, removal -> post.find(id)?.let { requestRemoval(it, removal) } },
            onRemovalFinished = { id -> post.find(id)?.let(::finishRemoval) },
            onOpenMoreSheet = { id -> post.find(id)?.let { moreSheetPost = it } },
            onLongPressLikeHint = { notice("长按点赞") },
            onOpenRepostDetail = { id -> post.find(id)?.let { navigate(AppPage.Detail(it)) } },
        )

    private fun rememberAuthor(post: Status) {
        if (post.author.name.isNotBlank() && post.author.id.isNotBlank()) authors[post.author.name] = post.author.id
        post.repost?.let(::rememberAuthor)
    }

    fun openAuthor(
        user: String,
        post: Status? = null,
    ) {
        val uid =
            when (user) {
                post?.author?.name -> post.author.id
                post?.repost?.author?.name -> post.repost?.author?.id
                else -> authors[user] ?: user.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            }
        if (!uid.isNullOrBlank()) {
            navigate(AppPage.Profile(uid))
        } else {
            scope.launch {
                when (val result = source.api.userIdByName(user)) {
                    is WeiboResult.Success -> navigate(AppPage.Profile(result.value))
                    is WeiboResult.Failure -> notice("暂时无法打开该用户主页")
                }
            }
        }
    }

    fun openContentLink(url: String) {
        val loopback = source.api.loopbackOrigin
        val directId = extractWeiboStatusId(url, loopback)
        when {
            directId != null -> openStatusByLink(directId)
            !model.isFixtureAccountTrial && isWeiboShortLink(url, loopback) -> resolveShortLink(url)
            else -> openLink(url)
        }
    }

    private fun openStatusByLink(id: String) {
        pendingLinkJob?.cancel()
        pendingLinkJob = scope.launch { openLoadedStatus(id) }
    }

    private fun resolveShortLink(url: String) {
        pendingLinkJob?.cancel()
        pendingLinkJob =
            scope.launch {
                val statusId = shortLinkResolver.resolveStatusId(url)
                ensureActive()
                if (statusId != null) {
                    openLoadedStatus(statusId)
                } else {
                    withContext(Dispatchers.Main.immediate) { openLink(url) }
                }
            }
    }

    private suspend fun openLoadedStatus(id: String) {
        val result = repository.detail(id)
        currentCoroutineContext().ensureActive()
        withContext(Dispatchers.Main.immediate) {
            when (result) {
                is WeiboResult.Success -> navigate(AppPage.Detail(result.value))
                is WeiboResult.Failure -> notice(result.result.userFailureMessage("暂时无法打开原微博"))
            }
        }
    }

    fun openLink(
        url: String,
        preferExternalApp: Boolean = false,
    ) {
        if (model.isFixtureAccountTrial) {
            notice("隔离试次不访问外部网页")
            return
        }
        val uri = url.toUri().let { if (it.scheme == "http") it.buildUpon().scheme("https").build() else it }
        if (uri.scheme != "https") {
            notice("无法打开此链接")
            return
        }
        try {
            if (!preferExternalApp && model.readerPreferences.value.useCustomTabs) {
                val colorScheme =
                    when (model.state.value.appearance) {
                        Appearance.System -> CustomTabsIntent.COLOR_SCHEME_SYSTEM
                        Appearance.Light -> CustomTabsIntent.COLOR_SCHEME_LIGHT
                        Appearance.Dark -> CustomTabsIntent.COLOR_SCHEME_DARK
                    }
                CustomTabsIntent
                    .Builder()
                    .setColorScheme(colorScheme)
                    .build()
                    .launchUrl(context, uri)
            } else {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            }
        } catch (_: android.content.ActivityNotFoundException) {
            notice("没有可打开此链接的应用")
        }
    }

    private fun openImages(
        post: Status,
        index: Int,
    ) {
        val pictures = post.media.filterIsInstance<PostMedia.Picture>()
        if (index in pictures.indices) media = MediaPage.Images(pictures, index, owningPostId = post.mblogId)
    }

    private fun openVideo(
        post: Status,
        mediaIndex: Int,
    ) {
        val selected = post.media.getOrNull(mediaIndex)
        if (selected is PostMedia.Picture && selected.livePhoto != null) {
            val index = post.media.take(mediaIndex).count { it is PostMedia.Picture }
            openImages(post, index)
        } else if (selected is PostMedia.Video) {
            val index = post.media.take(mediaIndex).count { it is PostMedia.Video && it.preferredUrl != null }
            val unmetered = NetworkQualityAdvisor.isUnmeteredWifi(context)
            val playable =
                post.videos
                    .filter { it.preferredUrl != null }
                    .map { it.prioritizeVariant(unmetered) }
            if (selected.preferredUrl != null) {
                val route = MediaPage.Videos(post.copy(media = playable), index)
                VideoActivity.open(context, model, source, route, snackbar) { navigate(AppPage.Login()) }
            }
        }
    }

    private fun engage(
        post: Status,
        action: StatusAction,
    ) {
        val summary = post.targetSummary()
        when (action) {
            StatusAction.Comment -> source.editor.open(ComposeMode.Comment(post.id, summary))
            StatusAction.Repost -> source.editor.open(ComposeMode.Repost(post.id, summary))
            StatusAction.Like, StatusAction.Favorite -> toggleEngagement(post, action)
        }
    }

    fun toggleEngagement(
        post: Status,
        action: StatusAction,
    ) {
        scope.launch {
            val key = post.id to action
            val previous = displayedStatus(post)
            if (!engagementWrites.add(key)) return@launch
            try {
                val like = action == StatusAction.Like
                val enabled = if (like) previous.details.liked != true else previous.details.favorited != true
                localChanges[post.id] = previous.toggle(action, enabled)
                val result =
                    if (like) {
                        repository.setLike(previous, enabled)
                    } else {
                        repository.setFavorite(previous, enabled)
                    }
                if (result.success) {
                    confirmedEngagement[key] = enabled
                } else {
                    localChanges[post.id]?.let { localChanges[post.id] = it.restoreEngagement(previous, action) }
                    notice("操作未完成，请重试")
                }
            } finally {
                engagementWrites.remove(key)
            }
        }
    }

    fun confirmedRemoved(
        postId: String,
        action: StatusAction,
    ): Boolean = confirmedEngagement[postId to action] == false

    fun displayedStatus(post: Status): Status {
        val overlay = localChanges[post.id] ?: return post

        fun changed(action: StatusAction): Boolean {
            val key = post.id to action
            return key in engagementWrites || key in confirmedEngagement
        }

        val likeChanged = changed(StatusAction.Like)
        val favoriteChanged = changed(StatusAction.Favorite)
        return post.copy(
            details =
                post.details.copy(
                    liked = if (likeChanged) overlay.details.liked else post.details.liked,
                    favorited = if (favoriteChanged) overlay.details.favorited else post.details.favorited,
                ),
            attitudesCount = if (likeChanged) overlay.attitudesCount else post.attitudesCount,
        )
    }

    fun requestRemoval(
        post: Status,
        removal: StatusRemoval,
    ) {
        if (removal == StatusRemoval.Hide) hideUndoPosition?.capture(post.id) else hideUndoPosition?.clear()
        if (removal == StatusRemoval.MuteKeyword) keywordPost = post else pending[post.id] = removal
    }

    fun addRule(
        type: MuteRuleType,
        input: String,
    ) {
        val pattern = normalizeMuteRulePattern(type, input) ?: return
        scope.launch { repository.putMuteRule(newMuteRule(type, pattern)) }
    }

    fun hidePostLocally(postId: String) {
        hidden[postId] = true
        repository.hide(postId)
    }

    private fun finishRemoval(post: Status) {
        val removal = pending.remove(post.id) ?: return
        val rule =
            post.author.id
                .takeIf { removal == StatusRemoval.MuteAuthor && it.isNotBlank() }
                ?.let { newMuteRule(MuteRuleType.USER_ID, it) }
        hidden[post.id] = true
        repository.hide(post.id)
        scope.launch {
            rule?.let { repository.putMuteRule(it) }
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.offerStatusUndo(if (rule == null) "已隐藏微博" else "已屏蔽作者")) {
                rule?.let { repository.deleteMuteRule(it.id) }
                if (removal == StatusRemoval.Hide) hideUndoPosition?.undo(post.id)
                hidden.remove(post.id)
                repository.undoHide(post.id)
            }
        }
    }
}

private fun PostMedia.Video.prioritizeVariant(unmetered: Boolean): PostMedia.Video {
    val index = NetworkQualityAdvisor.choosePreferredVideoIndex(variants, unmetered)
    return if (variants.size > 1 && index in 1..variants.lastIndex) {
        copy(variants = listOf(variants[index]) + variants.filterIndexed { i, _ -> i != index })
    } else {
        this
    }
}

@Composable
internal fun rememberSourceScope(app: AppWorkspace): CoroutineScope {
    val scope =
        remember(app) {
            val parent = app.scope.coroutineContext
            CoroutineScope(parent + SupervisorJob(parent[Job]))
        }
    DisposableEffect(scope) { onDispose { scope.cancel() } }
    return scope
}

internal fun newMuteRule(
    type: MuteRuleType,
    pattern: String,
) = MuteRule(UUID.randomUUID().toString(), type, pattern, enabled = true, createdAtMs = System.currentTimeMillis())

private fun Status.find(id: String): Status? = if (this.id == id) this else repost?.find(id)

@Composable
internal fun AppStatusCard(
    card: PreparedStatusCard,
    modifier: Modifier = Modifier,
    readDimmed: Boolean = false,
    header: (@Composable () -> Unit)? = null,
) {
    val app = LocalAppWorkspace.current
    val post = card.post
    if (app.hidden[post.id] == true) return
    val current = app.displayedStatus(post)
    val item = remember(card, current) { card.item.copy(engagement = current.cardEngagement()) }
    val actions = remember(app, current) { app.cardActions(current) }
    StatusCard(
        item,
        actions,
        modifier,
        removalPending = app.pending[post.id] != null,
        readDimmed = readDimmed,
        header = header,
    )
}

@Composable
internal fun rememberPreparedCards(posts: List<Status>): List<PreparedStatusCard> {
    val app = LocalAppWorkspace.current
    val latestPosts by rememberUpdatedState(posts)
    val flow = remember(app) { app.observeCards(snapshotFlow { latestPosts }) { it } }
    val batch by flow.collectAsState(initial = null)
    return remember(batch) {
        batch
            ?.cards
            ?.values
            ?.toList()
            .orEmpty()
    }
}

private val UnsupportedTimelineGroupTitles = setOf("群微博", "超话社区", "最新微博")
private const val LATEST_WEIBO_GROUP_PREFIX = "11000"
private const val REAL_WEIBO_GROUP_ID_MIN_LENGTH = 10

internal fun visibleTimelineGroups(groups: List<FeedGroup>): List<FeedGroup> {
    val allowedTypes = setOf("20", "9", "10")
    val titles = mutableSetOf(ALL_FOLLOWED_LABEL)
    val ids = mutableSetOf<String>()
    return groups.filter { (it.isCustom || it.type in allowedTypes) && it.id.isNotBlank() }.filter { group ->
        val title =
            Normalizer
                .normalize(group.name, Normalizer.Form.NFKC)
                .filterNot(Char::isWhitespace)
                .lowercase()
        val id = group.id.trim()
        val redundantLatest = id.length >= REAL_WEIBO_GROUP_ID_MIN_LENGTH && id.startsWith(LATEST_WEIBO_GROUP_PREFIX)
        val invalidTitle = title.isEmpty() || title in UnsupportedTimelineGroupTitles || redundantLatest
        if (invalidTitle || id in ids || title in titles) {
            false
        } else {
            ids.add(id)
            titles.add(title)
            true
        }
    }
}

private val RegionPrefix = Regex("^(?:(?:发布于|来自)[\\s:：]*)+")

internal fun normalizeRegion(region: String?): String? =
    region
        ?.trim()
        ?.replaceFirst(RegionPrefix, "")
        ?.trim()
        ?.takeIf(String::isNotEmpty)

@Composable
internal fun rememberEmojiCatalog(app: AppWorkspace): EmojiCatalog? {
    val catalog by app.model.emojis.collectAsState()
    return catalog?.takeIf { it.source === app.source }
}

@Composable
internal fun rememberCardItem(post: Status): StatusCardItem? {
    val app = LocalAppWorkspace.current
    val catalog = rememberEmojiCatalog(app)
    return androidx.compose.runtime.key(app, post, catalog) {
        val item by produceState(app.cardItems.get(post to catalog)) {
            value = withContext(Dispatchers.Default) { app.prepareCard(post, catalog) }
        }
        item
    }
}

private suspend fun AppWorkspace.prepareCard(
    post: Status,
    catalog: EmojiCatalog?,
): StatusCardItem {
    val key = post to catalog
    return cardItems.get(key) ?: post.toCardItem(catalog?.entries.orEmpty()).also { cardItems.put(key, it) }
}

internal suspend fun Status.toCardItem(emojis: Map<String, Emoji>): StatusCardItem =
    StatusCardItem(
        id = id,
        author = author,
        timeLabel = createdAt?.let(TimeFormat::format).orEmpty(),
        spans = RichText.parse(displayText, emojis, textIsRaw),
        article = article,
        linkPreview = linkPreview,
        urlCards = urlCards,
        originalLinkCount = rawLinkCount,
        ipLocation = normalizeRegion(regionName),
        source = sourceLabel,
        editLabel = "已编辑".takeIf { editCount > 0 },
        isLongText = details.isLongText,
        media = media,
        mediaMetadata =
            media
                .mapIndexed { index, item ->
                    val variant = (item as? PostMedia.Video)?.variants?.firstOrNull()
                    val meta = mediaMeta.getOrNull(index)
                    index to
                        MediaPreviewMetadata(
                            variant?.width ?: meta?.width,
                            variant?.height ?: meta?.height,
                            meta?.cutType == 1,
                            meta?.isGif == true,
                            meta?.durationSeconds?.times(MILLIS_PER_SECOND),
                        )
                }.toMap(),
        quote =
            repost?.let {
                if (it.isDeleted) {
                    StatusQuote.Unavailable
                } else {
                    StatusQuote.Visible(it.toCardItem(emojis))
                }
            },
        engagement = cardEngagement(),
    )

private fun Status.toggle(
    action: StatusAction,
    enabled: Boolean,
): Status =
    if (action == StatusAction.Like) {
        val delta = if (enabled) 1 else -1
        copy(
            details = details.copy(liked = enabled),
            attitudesCount = (attitudesCount.toLong() + delta).coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
        )
    } else {
        copy(details = details.copy(favorited = enabled))
    }

private fun Status.restoreEngagement(
    previous: Status,
    action: StatusAction,
): Status =
    if (action == StatusAction.Like) {
        copy(details = details.copy(liked = previous.details.liked), attitudesCount = previous.attitudesCount)
    } else {
        copy(details = details.copy(favorited = previous.details.favorited))
    }

internal fun Status.cardEngagement() =
    StatusEngagement(
        repostsCount.toLong(),
        commentsCount.toLong(),
        attitudesCount.toLong(),
        liked = details.liked == true,
        favorited = details.favorited == true,
    )

internal suspend fun Comment.toCommentItem(emojis: Map<String, Emoji>): com.weiboreopen.app.ui.detail.CommentItem =
    com.weiboreopen.app.ui.detail.CommentItem(
        id,
        author,
        RichText.parse(text, emojis, textIsRaw),
        createdAt?.let(TimeFormat::format).orEmpty(),
        normalizeRegion(regionName),
        likesCount.toLong(),
        liked,
        floorNumber,
        listOfNotNull(picUrl?.let { PostMedia.Picture(it, null, null) }),
        isLikedByAuthor,
        replies.map { it.toCommentItem(emojis) },
        totalReplies.toLong(),
    )

private val TimeFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())
