package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.app.ui.profile.ProfileAction
import com.weiboreopen.app.ui.profile.ProfileTab
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FollowDirectionLoopbackTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val responses = FollowResponses()
    private val snackbar = SnackbarHostState()
    private lateinit var workspace: AppWorkspace
    private lateinit var parent: CoroutineScope
    private lateinit var server: MockWebServer
    private lateinit var model: WeiboAppViewModel

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        server = MockWebServer().apply { dispatcher = responses }
        val origin = server.url("/").toString().trimEnd('/')
        val api = WeiboAjaxClient(origin, allowLoopback = true)
        val database = openLoopbackDatabase(app, true)
        val repository = WeiboRepository(api, database, WeiboPayloads(origin))
        parent = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val source = AppSource(api, database, repository, parent, "loopback-isolated", initialUid = "6005")
        compose.runOnIdle {
            val factory = ViewModelProvider.AndroidViewModelFactory(app)
            model = ViewModelProvider(compose.activity, factory)[WeiboAppViewModel::class.java]
        }
        workspace = AppWorkspace(source, model, snackbar, app) {}
    }

    @Test
    fun cancelHotTopics() = cancelHot(false)

    @Test
    fun cancelHotFeed() = cancelHot(true)

    private fun cancelHot(feed: Boolean) {
        val owner = DiscoveryState(workspace, parent)

        fun loading() = if (feed) owner.state.hotFeedLoading else owner.state.hotLoading

        fun start() = parent.launch { if (feed) owner.hotFeed() else owner.hot() }

        val first = compose.runOnIdle { start() }
        awaitMain { responses.hotPaths.size == 1 }
        assertTrue(loading())
        compose.runOnIdle { first.cancel() }
        responses.releaseHot.countDown()
        awaitMain { first.isCompleted }
        assertTrue(first.isCancelled)
        assertEquals(false, loading())
        val second = compose.runOnIdle { start() }
        awaitMain { second.isCompleted }
        val path = if (feed) "/ajax/feed/discoverHot" else "/ajax/side/hotSearch"
        assertEquals(listOf(path, path), responses.hotPaths.toList())
        assertEquals(1, if (feed) owner.state.hotFeed.size else owner.state.hotTopics.size)
        assertEquals(false, loading())
    }

    @Test
    fun retryExhaustedRefresh() = retryTimeline(false, 1)

    @Test
    fun retryPendingRefresh() = retryTimeline(true, 1)

    @Test
    fun retryAppend() = retryTimeline(true, 2)

    private fun retryTimeline(
        more: Boolean,
        failed: Int,
    ) {
        responses.more = more
        val owner = ProfileState(workspace, parent, FOLLOW_TARGET, false)
        compose.runOnIdle { owner.ensureLoaded(0) }
        awaitMain { owner.state.posts.run { items.isNotEmpty() && !loading } }
        assertEquals(more, owner.state.posts.hasMore)
        compose.runOnIdle {
            if (failed == 1) owner.ensureLoaded(1) else owner.perform(ProfileAction.LoadMore(ProfileTab.Posts))
        }
        awaitMain { owner.state.posts.error != null }
        assertEquals(listOf(1, failed), responses.pages.toList())
        compose.runOnIdle { owner.perform(ProfileAction.RetryTimeline(ProfileTab.Posts)) }
        awaitMain { responses.pages.size == 3 && !owner.state.posts.loading }
        assertEquals(listOf(1, failed, failed), responses.pages.toList())
        assertEquals(null, owner.state.posts.error)
    }

    @Test
    fun editHistoryRetriesFailedAppend() {
        val post = requireNotNull(WeiboPayloads().status(Json.parseToJsonElement("""{"id":42}""")))
        val owner = DetailState(workspace, post)
        try {
            compose.runOnIdle { owner.loadEditHistory() }
            awaitMain { owner.state.hasMoreEditHistory }
            compose.runOnIdle { owner.loadMoreEditHistory() }
            awaitMain { owner.state.editHistoryError != null }
            assertEquals(listOf(1, 2), responses.pages.toList())
            assertEquals(1, owner.state.editHistory?.size)
            compose.runOnIdle { owner.retryEditHistory() }
            awaitMain { owner.state.editHistory?.size == 2 }
            assertEquals(listOf(1, 2, 2), responses.pages.toList())
            assertEquals(false, owner.state.hasMoreEditHistory)
        } finally {
            owner.close()
        }
    }

    @After
    fun cleanup() {
        responses.releaseHot.countDown()
        responses.releaseRejection.countDown()
        val retirement = compose.runOnIdle { workspace.source.retire() }
        compose.waitUntil(5_000) { retirement.isCompleted }
        workspace.source.database.close()
        parent.cancel()
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
        server.close()
    }

    @Test
    fun authorFollowUsesOnlyKnownDirectionAndPreservesStateAfterRejection() {
        compose.runOnIdle { model.initialize(true, true) }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready) { "Isolation startup failed: ${model.state.value.message}" }
        exerciseFollow(AppPage.Profile(FOLLOW_TARGET))
    }

    @Test
    fun relationFollowUsesOnlyKnownDirectionAndPreservesStateAfterRejection() {
        exerciseFollow(AppPage.Relations("6005", followers = true))
    }

    @Test
    fun lateSearchFollowFailureKeepsTheNewQueryAndAllItsRows() {
        val search = openSearch()
        startRejectedSearchFollow()
        submitSearch("乙查询")
        assertEquals("乙查询", search.state.visibleSearchQuery)
        assertEquals(listOf("甲查询"), responses.userQueries.toList())
        assertEquals(emptyList<String>(), responses.searchCompletions.toList())

        responses.releaseRejection.countDown()
        awaitMain { search.state.userResults.map { it.name } == listOf("乙查询一", "乙查询二") }
        assertEquals(listOf("甲查询", "乙查询"), responses.userQueries.toList())
        assertEquals(listOf("503 $REJECTED_AUTHOR", "200 乙查询"), responses.searchCompletions.toList())
        val expected = search.state.userResults
        finishSearchRejection()

        assertEquals("乙查询", search.state.visibleSearchQuery)
        assertEquals(expected, search.state.userResults)
        assertSearchRow("乙查询一", "已关注")
        assertSearchRow("乙查询二", "关注")
    }

    @Test
    fun lateSearchFollowFailureRollsBackOnlyTheRejectedAuthor() {
        openSearch()
        assertNoSearchAction("未知作者")
        assertEquals(emptyList<String>(), responses.writes.toList())
        startRejectedSearchFollow()
        searchButton("作者乙", "关注").performClick()
        assertSearchRow("作者乙", "已关注")
        searchButton("作者甲", "已关注").performClick()
        assertSearchRow("作者甲", "已关注")
        assertEquals(listOf("POST create $REJECTED_AUTHOR"), responses.writes.toList())
        assertEquals(emptyList<String>(), responses.searchCompletions.toList())

        responses.releaseRejection.countDown()
        awaitMain { acceptedSearchWrite.isCompleted }
        assertEquals(listOf("503 $REJECTED_AUTHOR", "200 $ACCEPTED_AUTHOR"), responses.searchCompletions.toList())
        finishSearchRejection()

        assertSearchRow("作者甲", "关注")
        assertSearchRow("作者乙", "已关注")
        assertNoSearchAction("未知作者")
        awaitMain { snackbar.currentSnackbarData?.visuals?.message == "关注状态更新失败，请重试" }
        assertEquals(listOf("POST create $REJECTED_AUTHOR", "POST create $ACCEPTED_AUTHOR"), responses.writes.toList())
    }

    private val receivedSearchRejection = CompletableDeferred<Unit>()
    private val releaseSearchCompletion = CompletableDeferred<Unit>()
    private val acceptedSearchWrite = CompletableDeferred<Unit>()

    private fun openSearch(): DiscoveryState {
        val page = AppPage.Search(topic = "甲查询")
        val owner = DiscoveryState(workspace, parent, ::holdSearchFailure)
        compose.runOnIdle { workspace.searchPages[page] = owner }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    AppContent(page, HomeTab.Feed, M0State(false, true, ready = true), FeedRetap(), {}, {}, {})
                }
            }
        }
        awaitMain { owner.state.visibleSearchQuery == "甲查询" }
        compose.onNodeWithText("用户").performClick()
        awaitMain { owner.state.userResults.size == 3 }
        assertSearchRow("作者甲", "关注")
        return owner
    }

    private suspend fun holdSearchFailure(
        id: String,
        following: Boolean,
    ): com.weiboreopen.core.WeiboWriteResult {
        val result = workspace.repository.setFollow(id, following)
        if (id == REJECTED_AUTHOR) {
            check(!result.success)
            receivedSearchRejection.complete(Unit)
            releaseSearchCompletion.await()
        } else {
            check(result.success)
            acceptedSearchWrite.complete(Unit)
        }
        return result
    }

    private fun submitSearch(query: String) {
        val field = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetText))
        field.performTextReplacement(query)
        field.performImeAction()
        field.assertTextEquals(query)
    }

    private fun startRejectedSearchFollow() {
        searchButton("作者甲", "关注").performClick()
        awaitMain { responses.writes == listOf("POST create $REJECTED_AUTHOR") }
        assertSearchRow("作者甲", "已关注")
    }

    private fun finishSearchRejection() {
        awaitMain { receivedSearchRejection.isCompleted }
        compose.runOnIdle { releaseSearchCompletion.complete(Unit) }
        compose.waitForIdle()
    }

    private fun assertSearchRow(
        name: String,
        label: String,
    ) {
        searchButton(name, label).assertExists()
    }

    private fun assertNoSearchAction(name: String) {
        val row = compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot
        val actions = followLabel("关注") or followLabel("已关注") or followLabel("关注状态未知")
        val buttons = compose.onAllNodes(actions).fetchSemanticsNodes()
        assertTrue(buttons.none { it.boundsInRoot.center.y in row.top..row.bottom })
    }

    private fun searchButton(
        name: String,
        label: String,
    ): SemanticsNodeInteraction {
        val row = compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot
        val buttons = compose.onAllNodes(followLabel(label))
        val nodes = buttons.fetchSemanticsNodes()
        val index =
            nodes.indices.singleOrNull { index ->
                val center = nodes[index].boundsInRoot.center.y
                center >= row.top && center <= row.bottom
            }
        return buttons[checkNotNull(index) { "No unique '$label' button in the row for '$name'" }]
    }

    private fun exerciseFollow(page: AppPage) {
        val edition = mutableIntStateOf(0)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    key(edition.intValue) {
                        AppContent(page, HomeTab.Feed, M0State(false, true, ready = true), FeedRetap(), {}, {}, {})
                    }
                }
            }
        }
        awaitMain { compose.onAllNodes(hasText("合成作者")).fetchSemanticsNodes().isNotEmpty() }
        button("关注状态未知").assertDoesNotExist()
        button("关注").assertDoesNotExist()
        button("已关注").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<String>(), responses.writes.toList()) }

        compose.runOnIdle {
            responses.following = false
            workspace.relationLists.clear()
            // Simulate leaving the page, not just recomposing a retained route.
            workspace.removePage(page, emptyList())
            edition.intValue++
        }
        val hasUnfollowMenu = page is AppPage.Profile
        awaitLabel("关注")
        rejectWrite("关注", false, hasUnfollowMenu)
        acceptWrite("关注", "已关注", true, hasUnfollowMenu)
        rejectWrite("已关注", true, hasUnfollowMenu)
        acceptWrite("已关注", "关注", false, hasUnfollowMenu)
        assertEquals(
            listOf(
                "POST create $FOLLOW_TARGET",
                "POST create $FOLLOW_TARGET",
                "POST destory $FOLLOW_TARGET",
                "POST destory $FOLLOW_TARGET",
            ),
            responses.writes.toList(),
        )
    }

    private fun rejectWrite(
        label: String,
        expected: Boolean,
        hasUnfollowMenu: Boolean,
    ) {
        responses.reject = true
        val start = responses.writes.size
        triggerFollowAction(label, hasUnfollowMenu)
        compose.waitUntil("follow POST received by loopback", 5_000) { responses.writes.size > start }
        awaitMain { snackbar.currentSnackbarData?.visuals?.message == "关注状态更新失败，请重试" }
        awaitLabel(label)
        assertEquals(expected, responses.following)
        compose.runOnIdle { snackbar.currentSnackbarData?.dismiss() }
    }

    private fun acceptWrite(
        label: String,
        updatedLabel: String,
        expected: Boolean,
        hasUnfollowMenu: Boolean,
    ) {
        responses.reject = false
        triggerFollowAction(label, hasUnfollowMenu)
        compose.waitUntil(5_000) { responses.following == expected }
        awaitMain {
            compose.onAllNodes(followLabel(updatedLabel) and isEnabled()).fetchSemanticsNodes().size == 1
        }
    }

    private fun triggerFollowAction(
        label: String,
        hasUnfollowMenu: Boolean,
    ) {
        button(label).performClick()
        if (hasUnfollowMenu && label == "已关注") {
            compose.onNodeWithText("取消关注").performClick()
        }
    }

    private fun awaitLabel(label: String) {
        awaitMain {
            compose.onAllNodes(followLabel(label)).fetchSemanticsNodes().size == 1
        }
    }

    private fun awaitMain(condition: () -> Boolean) {
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    private fun button(label: String) = compose.onNode(followLabel(label))

    private fun followLabel(label: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(label)))
}

private const val FOLLOW_TARGET = "7302"
private const val REJECTED_AUTHOR = "7311"
private const val ACCEPTED_AUTHOR = "7312"

private class FollowResponses : Dispatcher() {
    val hotPaths = CopyOnWriteArrayList<String>()
    val releaseHot = CountDownLatch(1)
    val pages = CopyOnWriteArrayList<Int>()

    @Volatile
    var more: Boolean? = null

    val writes = CopyOnWriteArrayList<String>()
    val userQueries = CopyOnWriteArrayList<String>()
    val searchCompletions = CopyOnWriteArrayList<String>()
    val releaseRejection = CountDownLatch(1)

    @Volatile
    var following: Boolean? = null

    @Volatile
    var reject = false

    override fun dispatch(request: RecordedRequest): MockResponse =
        when (val path = request.requestUrl?.encodedPath) {
            "/ajax/profile/info" -> json("""{"ok":1,"data":{"user":${user()}}}""")
            "/ajax/friendships/followers" -> json("""{"ok":1,"data":{"users":[${user()}],"next_page":0}}""")
            "/ajax/statuses/editHistory" -> {
                val page = requireNotNull(request.requestUrl?.queryParameter("page")).toInt()
                pages += page
                if (pages.size == 2) {
                    MockResponse().setResponseCode(503)
                } else {
                    json("""{"ok":1,"data":{"list":[{"id":$page,"text":"版本$page"}],"total":2,"next_page":2}}""")
                }
            }
            "/ajax/statuses/mymblog" -> profilePage(request)
            "/ajax/side/hotSearch", "/ajax/feed/discoverHot" -> {
                hotPaths += path
                check(releaseHot.await(10, TimeUnit.SECONDS))
                json("""{"ok":1,"data":{"statuses":[{"id":42,"text":"样本"}],"realtime":[{"word":"样本"}]}}""")
            }
            "/ajax/search/all" -> json("""{"ok":1,"data":{"statuses":[]}}""")
            "/ajax/search/users" -> searchUsers(request)
            "/ajax/friendships/create", "/ajax/friendships/destory" -> write(request, path.substringAfterLast('/'))
            else -> MockResponse().setResponseCode(404)
        }

    private fun profilePage(request: RecordedRequest): MockResponse {
        if (more == null) return json("""{"ok":1,"data":{"list":[]}}""")
        pages += requireNotNull(request.requestUrl?.queryParameter("page")).toInt()
        val next = if (more == true) 2 else 0
        return if (pages.size == 2) {
            MockResponse().setResponseCode(503)
        } else {
            json("""{"ok":1,"data":{"list":[{"id":42,"text":"样本"}],"next_page":$next}}""")
        }
    }

    private fun write(
        request: RecordedRequest,
        operation: String,
    ): MockResponse {
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        val idKey = if (operation == "create") "friend_uid" else "uid"
        val id = body.getValue(idKey).jsonPrimitive.content
        writes += "${request.method} $operation $id"
        return when {
            id == REJECTED_AUTHOR -> {
                check(releaseRejection.await(10, TimeUnit.SECONDS))
                searchCompletions += "503 $id"
                MockResponse().setResponseCode(503)
            }
            id == ACCEPTED_AUTHOR -> {
                searchCompletions += "200 $id"
                json("""{"ok":1}""")
            }
            reject -> MockResponse().setResponseCode(503)
            else -> {
                following = operation == "create"
                json("""{"ok":1,"data":{"user":${user()}}}""")
            }
        }
    }

    private fun searchUsers(request: RecordedRequest): MockResponse {
        val query = requireNotNull(request.requestUrl?.queryParameter("q"))
        userQueries += query
        val rows =
            when (query) {
                "甲查询" ->
                    listOf(
                        author(REJECTED_AUTHOR, "作者甲", false),
                        author(ACCEPTED_AUTHOR, "作者乙", false),
                        author("7313", "未知作者", null),
                    )
                "乙查询" -> listOf(author("7314", "乙查询一", true), author("7315", "乙查询二", false))
                else -> error("Unexpected search query: $query")
            }
        if (query == "乙查询") searchCompletions += "200 $query"
        return json("""{"ok":1,"data":{"users":[${rows.joinToString()}]}}""")
    }

    private fun author(
        id: String,
        name: String,
        following: Boolean?,
    ): String {
        val direction = following?.let { ",\"following\":$it" }.orEmpty()
        return """{"id":$id,"screen_name":"$name"$direction}"""
    }

    private fun user(): String {
        val direction = following?.let { ",\"following\":$it" }.orEmpty()
        return """{"id":$FOLLOW_TARGET,"screen_name":"合成作者","follow_me":true$direction}"""
    }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
