package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.app.ui.components.StatusEngagement
import com.weiboreopen.app.ui.profile.RelationListScreen
import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.Author
import com.weiboreopen.core.FeedPage
import com.weiboreopen.core.PostDetails
import com.weiboreopen.core.RichText
import com.weiboreopen.core.SentCommentEntity
import com.weiboreopen.core.Status
import com.weiboreopen.core.UserProfile
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AsyncListTopAnchorTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var application: android.app.Application
    private lateinit var room: WeiboDatabase
    private lateinit var scope: CoroutineScope
    private var activeWorkspace: AppWorkspace? = null

    @Before
    fun setUp() {
        application = RuntimeEnvironment.getApplication()
        room = openLoopbackDatabase(application, true)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        activeWorkspace?.let { workspace ->
            workspace.clear()
            runBlocking { workspace.source.retire().join() }
        }
        activeWorkspace = null
        scope.cancel()
        room.close()
    }

    @Test
    fun myInteractionsFavoritesStayAtTopAfterAsyncLoad() {
        val workspace = buildWorkspace()
        val deferred = CompletableDeferred<WeiboResult<FeedPage>>()
        val owner = MyActivityOwner(readComments = { _, _ -> emptyFlow() }) { deferred.await() }
        val position = LazyListState()
        val sampleStatuses = (1..25).map { sampleStatus("fav-$it", "收藏第 $it 条") }

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    LaunchedEffect(owner) { owner.ensureLoaded(SavedTab.Favorites) }
                    val cards = owner.posts.map { preparedCard(it) }
                    MyActivityList(
                        owner = owner,
                        tab = SavedTab.Favorites,
                        position = position,
                        cards = cards,
                        openComment = {},
                        more = {},
                    )
                }
            }
        }

        // Initial loading state places the footer at index 0.
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
            owner.loading
        }
        compose.waitForIdle()

        deferred.complete(
            WeiboResult.Success(
                FeedPage(
                    posts = sampleStatuses,
                    nextCursor = "cursor-2",
                    nextPage = 2,
                ),
            ),
        )
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
            compose.onAllNodes(hasText("收藏第 1 条")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("收藏第 1 条").assertIsDisplayed()
        assertEquals(0, position.firstVisibleItemIndex)
    }

    @Test
    fun myInteractionsCommentsStayAtTopAfterAsyncLoad() {
        val workspace = buildWorkspace()
        val commentsReady = CompletableDeferred<List<SentCommentEntity>>()
        val owner =
            MyActivityOwner(
                readComments = { _, _ ->
                    kotlinx.coroutines.flow.flow {
                        emit(emptyList())
                        emit(commentsReady.await())
                    }
                },
            ) { null }
        val position = LazyListState()

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    LaunchedEffect(owner) {
                        owner.observeComments("", 25)
                    }
                    MyActivityList(
                        owner = owner,
                        tab = SavedTab.Comments,
                        position = position,
                        cards = emptyList(),
                        openComment = {},
                        more = {},
                    )
                }
            }
        }

        compose.waitForIdle()
        commentsReady.complete(
            (1..25).map { i ->
                SentCommentEntity(
                    id = "c-$i",
                    statusId = "s-$i",
                    text = "评论第 $i 条",
                    sentAtMs = 1_700_000_000_000L - i * 1_000L,
                )
            },
        )
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30))
            owner.comments.size == 25
        }
        compose.waitForIdle()
        assertEquals(0, position.firstVisibleItemIndex)
        compose.onNodeWithText("评论第 1 条", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun relationListStaysAtTopAfterAsyncLoad() {
        var users by mutableStateOf<List<UserProfile>>(emptyList())
        var loading by mutableStateOf(true)
        var hasMore by mutableStateOf(false)
        val position = LazyListState()

        compose.setContent {
            MaterialTheme {
                RelationListScreen(
                    title = "关注列表",
                    users = users,
                    loading = loading,
                    error = null,
                    hasMore = hasMore,
                    position = position,
                    onUserClick = {},
                    onToggleFollow = { _, _ -> },
                    onLoadMore = {},
                    onRetry = {},
                    onBack = {},
                    refreshRequired = false,
                    onRefresh = {},
                )
            }
        }

        // Initial composition places loading skeleton at index 0.
        compose.onNodeWithContentDescription("正在加载用户").assertExists()

        compose.runOnIdle {
            users =
                (1..25).map { i ->
                    UserProfile(
                        id = "u-$i",
                        name = "关注用户 $i",
                        avatar = null,
                        description = "简介 $i",
                        followersCount = i.toLong() * 10,
                        friendsCount = i,
                        statusesCount = i,
                        following = true,
                    )
                }
            loading = false
            hasMore = true
        }
        compose.waitForIdle()
        compose.onNodeWithText("关注用户 1").assertIsDisplayed()
        assertEquals(0, position.firstVisibleItemIndex)
    }

    @Test
    fun browseHistoryPaneRendersTimelineCardsAndDeletesSingleItem() {
        val workspace = buildWorkspace()
        seedBrowseHistory(
            sampleStatus("hist-1", "第一条历史记录 #话题测试# https://example.com/a", "历史作者甲", 12, 34, 56),
            sampleStatus("hist-2", "第二条历史记录 正文内容", "历史作者乙", 3, 4, 5),
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    BrowseHistoryPane(back = {})
                }
            }
        }
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
            compose.onAllNodes(hasText("历史作者乙")).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(hasText("56", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("历史作者乙").assertIsDisplayed()
        compose.onNodeWithText("历史作者甲").assertIsDisplayed()
        compose.onAllNodes(hasText("浏览于 ", substring = true))[0].assertIsDisplayed()
        compose.onNodeWithText("56").assertIsDisplayed()
        compose.onAllNodesWithContentDescription("移除此条浏览记录")[0].performClick()
        compose.onNodeWithText("删除这条浏览记录？").assertExists()
        compose.onNodeWithText("删除").performClick()
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
            compose.onAllNodes(hasText("历史作者乙")).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("历史作者甲").assertIsDisplayed()
    }

    private fun seedBrowseHistory(
        older: Status,
        newer: Status,
    ) = runBlocking {
        room.browseHistory().upsert(
            com.weiboreopen.core.BrowseHistoryEntity(
                statusId = older.id,
                viewedAtMs = 1_765_400_000_000L,
                statusJson =
                    kotlinx.serialization.json.Json
                        .encodeToString(older),
            ),
        )
        room.browseHistory().upsert(
            com.weiboreopen.core.BrowseHistoryEntity(
                statusId = newer.id,
                viewedAtMs = 1_765_400_060_000L,
                statusJson =
                    kotlinx.serialization.json.Json
                        .encodeToString(newer),
            ),
        )
    }

    private fun buildWorkspace(): AppWorkspace {
        val api = WeiboAjaxClient("http://127.0.0.1:1", allowLoopback = true)
        val source = AppSource(api, room, WeiboRepository(api, room), scope)
        val model = WeiboAppViewModel(application)
        return AppWorkspace(source, model, SnackbarHostState(), application) {}.also { activeWorkspace = it }
    }

    private fun sampleStatus(
        id: String,
        text: String,
        authorName: String = "测试作者",
        reposts: Int = 1,
        comments: Int = 2,
        likes: Int = 3,
    ): Status =
        Status(
            id = id,
            mblogId = id,
            author = Author("author-$id", authorName, null, verified = true),
            text = text,
            createdAt = null,
            details =
                PostDetails(
                    isLongText = false,
                    ads = AdSignals(false, null, null, null, false, false),
                    favorited = true,
                    liked = false,
                ),
            media = emptyList(),
            repost = null,
            repostsCount = reposts,
            commentsCount = comments,
            attitudesCount = likes,
        )

    private fun preparedCard(status: Status): PreparedStatusCard =
        PreparedStatusCard(
            post = status,
            item =
                StatusCardItem(
                    id = status.id,
                    author = status.author,
                    timeLabel = "12-11 10:00",
                    spans = runBlocking { RichText.parse(status.text, emptyMap(), textIsRaw = false) },
                    media = emptyList(),
                    engagement =
                        StatusEngagement(
                            reposts = status.repostsCount.toLong(),
                            comments = status.commentsCount.toLong(),
                            likes = status.attitudesCount.toLong(),
                            liked = status.details.liked == true,
                            favorited = status.details.favorited == true,
                        ),
                    isLongText = status.details.isLongText,
                ),
        )
}
