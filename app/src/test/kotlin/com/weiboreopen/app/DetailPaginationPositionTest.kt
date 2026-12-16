package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.app.ui.detail.CommentSort
import com.weiboreopen.app.ui.detail.DetailTab
import com.weiboreopen.app.ui.detail.QuickReplyOutcome
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.Status
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import java.net.HttpURLConnection
import java.net.URI

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailPaginationPositionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val testName = TestName()

    private lateinit var workspace: AppWorkspace
    private lateinit var model: WeiboAppViewModel
    private val pages = mutableStateOf(emptyList<AppPage>())

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        compose.runOnIdle {
            model =
                ViewModelProvider(
                    compose.activity,
                    ViewModelProvider.AndroidViewModelFactory(app),
                )[WeiboAppViewModel::class.java]
            val fault =
                when (testName.methodName) {
                    "likesRetrySecondPage" -> "detail-likes-2"
                    "repostsRetrySecondPage" -> "detail-reposts-2"
                    "likesRetryFirstPage" -> "detail-likes-1"
                    "repostsRetryFirstPage" -> "detail-reposts-1"
                    "hotCommentsRetryCursor",
                    "appendErrorKeepsRetryAboveReplyBar",
                    "returningFromOtherTabsKeepsCommentViewport",
                    "changingSortRetainsRowsButDisablesTheOldCursor",
                    "mediaCoverKeepsTheCurrentFloorMounted",
                    -> "detail-comments-hot-2"
                    "latestCommentsRetryCursor" -> "detail-comments-latest-2"
                    "firstCommentsRetryCursor", "firstPageErrorSurvivesTabSwitch" -> "detail-comments-hot-1"
                    "commentSortDiscardsFailedCursor" -> "detail-comments-hot-2"
                    "repostRetryPositionAcrossHeldResponse" -> "detail-reposts-2-held"
                    "latestCommentRetryPositionAcrossHeldResponse" -> "detail-comments-latest-2-held"
                    "commentRetryPositionAcrossHeldResponse" -> "detail-comments-hot-2-held"
                    else -> null
                }
            model.initialize(true, true, FixtureReadOptions(detailPages = true, readFailure = fault))
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready) { "Isolation startup failed: ${model.state.value.message}" }
        workspace =
            AppWorkspace(requireNotNull(model.source.value), model, SnackbarHostState(), app) { pages.value += it }
    }

    @After
    fun cleanup() {
        workspace.clear()
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
    }

    @Test
    fun inlineSendOpensImageDraftWithoutConsumingIt() {
        openMain()
        val owner = workspace.detailPages.values.single()
        val postId = owner.post.id
        val draft =
            DraftPost(
                quickCommentDraftId(postId),
                DraftMode.Comment,
                postId,
                text = "Synthetic comment",
                updatedAtMs = 1L,
                imageUris = listOf("content://fixture/picture.png"),
            )
        runBlocking { workspace.repository.saveDraft(draft) }
        assertEquals(QuickReplyOutcome.OpenedEditor, runBlocking { owner.submitQuickReply(draft.text) })
        val editor = workspace.source.editor
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            editor.state.value?.imageUris == draft.imageUris
        }
        assertEquals(draft, runBlocking { workspace.draftsFlow.first().single() })
    }

    @Test
    fun firstPageErrorSurvivesTabSwitch() {
        openMain()
        scrollToLoaded("重试")
        val owner = workspace.detailPages.values.single()
        compose.runOnIdle {
            val error = requireNotNull(owner.state.error)
            owner.selectTab(DetailTab.Likes)
            owner.selectTab(DetailTab.Comments)
            assertEquals(error, owner.state.error)
            assertTrue(!owner.state.loading)
        }
        assertEquals(listOf("comment_page=Hot cursor=first rejected=true"), commentHistory())
    }

    @Test
    fun returningFromOtherTabsKeepsCommentViewport() {
        openMain()
        scrollToLoaded("评论分页样本18")
        val owner = workspace.detailPages.values.single()
        val target = compose.onNodeWithText("评论分页样本18")
        val before = target.fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { owner.selectTab(DetailTab.Reposts) }
        scrollToLoaded("详情转发正文09")
        compose.runOnIdle { owner.selectTab(DetailTab.Likes) }
        scrollToLoaded("详情赞用户02")
        compose.runOnIdle { owner.selectTab(DetailTab.Comments) }
        assertEquals(before, target.fetchSemanticsNode().boundsInRoot.top, 2f)
    }

    @Test
    fun changingSortRetainsRowsButDisablesTheOldCursor() {
        openMain()
        scrollToLoaded("加载更多")
        val owner = workspace.detailPages.values.single()
        compose.runOnIdle {
            val previous = owner.comments
            assertTrue(previous.isNotEmpty() && owner.state.hasMoreComments)
            owner.commentActions().onSort(CommentSort.Latest)
            assertEquals(previous, owner.comments)
            assertTrue(owner.state.loading && !owner.state.hasMoreComments)
        }
        scrollToLoaded("评论分页样本22")
        assertEquals("8522", compose.runOnIdle { owner.comments.first().id })
    }

    @Test
    fun mediaCoverKeepsTheCurrentFloorMounted() {
        openMain()
        scrollToLoaded("评论分页样本01")
        val owner = workspace.detailPages.values.single()
        val floor = runBlocking { owner.comments.first().toDetailCommentItem(emptyMap()) }
        compose.runOnIdle { owner.commentActions().onOpenFloor(floor) }
        awaitText("评论回复")
        val pictures = listOf(PostMedia.Picture("file:///synthetic-floor.jpg", null, null))
        compose.runOnIdle { workspace.media = MediaPage.Images(pictures, 0) }
        compose.onNodeWithText("评论回复").assertExists()
        compose.runOnIdle { workspace.media = null }
        compose.onNodeWithText("评论回复").assertExists()
        assertEquals(floor.id, owner.state.subFloor?.floorId)
    }

    @Test
    fun likesRetrySecondPage() = verifyPageRetry(true, 2)

    @Test
    fun repostsRetrySecondPage() = verifyPageRetry(false, 2)

    @Test
    fun likesRetryFirstPage() = verifyPageRetry(true, 1)

    @Test
    fun repostsRetryFirstPage() = verifyPageRetry(false, 1)

    @Test
    fun hotCommentsRetryCursor() = verifyCommentRetry(latest = false)

    @Test
    fun latestCommentsRetryCursor() = verifyCommentRetry(latest = true)

    @Test
    fun appendErrorKeepsRetryAboveReplyBar() {
        openMain()
        scrollToLoaded("加载更多")
        val owner = workspace.detailPages.values.single()
        val list = owner.position
        val verticalList =
            hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val listNode = compose.onNode(verticalList)
        listNode.performScrollToIndex(compose.runOnIdle { list.layoutInfo.totalItemsCount - 1 })
        compose.onNodeWithText("加载更多").performClick()
        awaitText("重试")

        val retry = compose.onNodeWithText("重试")
        assertEquals(retry.getUnclippedBoundsInRoot(), retry.getBoundsInRoot())
        val replyBar = compose.onNodeWithTag("detailQuickReplyBar").getBoundsInRoot()
        assertTrue(replyBar.top - retry.getUnclippedBoundsInRoot().bottom >= 16.dp)
    }

    @Test
    fun repostRetryPositionAcrossHeldResponse() = verifyRetryPosition(reposts = true)

    @Test
    fun commentRetryPositionAcrossHeldResponse() = verifyRetryPosition(reposts = false)

    @Test
    fun latestCommentRetryPositionAcrossHeldResponse() = verifyRetryPosition(reposts = false, latest = true)

    private fun verifyRetryPosition(
        reposts: Boolean,
        latest: Boolean = false,
    ) {
        val kind = if (reposts) "repost" else "comment"
        val body =
            when {
                reposts -> "详情转发正文10"
                latest -> "评论分页样本03"
                else -> "评论分页样本20"
            }
        val neighbor =
            when {
                reposts -> "详情转发用户10"
                latest -> "评论分页样本04"
                else -> "评论分页样本19"
            }
        val loading = if (reposts) "正在加载转发" else "正在加载评论"
        openRetryFooter(reposts, latest)
        val before = stableGeometry(kind, "error", body, neighbor)
        compose.onNodeWithText("重试").performClick()
        compose.waitUntil(5_000) {
            ShadowLog.getLogsForTag("WeiboFixture").any { it.msg == "${kind}_retry_hold=started" }
        }
        val during =
            try {
                compose.waitUntil(5_000) {
                    compose.onAllNodes(hasContentDescription(loading)).fetchSemanticsNodes().isNotEmpty()
                }
                stableGeometry(kind, "loading", body, neighbor)
            } finally {
                releaseDetailResponse()
            }
        val owner = workspace.detailPages.values.single()
        try {
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.runOnIdle { retryPageCommitted(owner, reposts, latest) }
            }
        } finally {
            println(ShadowLog.getLogsForTag("WeiboFixture").map { it.msg })
        }
        val after = stableGeometry(kind, "appended", body, neighbor)
        println("${kind}_retry_geometry delta_loading=${during.bodyY - before.bodyY}")
        println("${kind}_retry_geometry delta_append=${after.bodyY - during.bodyY}")
        assertPosition(before, during)
        assertPosition(before, after)
        val finalLabel =
            when {
                reposts -> "详情转发正文14"
                latest -> "评论分页样本01"
                else -> "评论分页样本22"
            }
        scrollToLoaded(finalLabel)
        compose.onNodeWithText("加载更多").assertDoesNotExist()
    }

    private fun retryPageCommitted(
        owner: DetailState,
        reposts: Boolean,
        latest: Boolean,
    ): Boolean {
        if (reposts) return owner.repostCards.size == 14
        val appendedKeys =
            if (latest) {
                listOf("comment:8502", "comment:8501")
            } else {
                listOf("comment:8521", "comment:8522")
            }
        val visibleKeys =
            owner.position.layoutInfo.visibleItemsInfo
                .map { it.key }
        return owner.comments.size == 22 && visibleKeys.containsAll(appendedKeys)
    }

    private fun openRetryFooter(
        reposts: Boolean,
        latest: Boolean,
    ) {
        openMain()
        if (reposts) {
            scrollToLoaded("转发 14")
            compose.onNodeWithText("转发 14").performClick()
        }
        if (latest) {
            scrollToLoaded("热门 ▾")
            compose.onNodeWithText("热门 ▾").performClick()
            compose.onNodeWithText("最新评论").performClick()
        }
        scrollToLoaded("加载更多")
        compose.onNodeWithText("加载更多").performClick()
        scrollToLoaded("重试")
        val list =
            workspace.detailPages.values
                .single()
                .position
        val last = compose.runOnIdle { list.layoutInfo.totalItemsCount - 1 }
        val verticalList =
            hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        compose.onNode(verticalList).performScrollToIndex(last)
    }

    private fun assertPosition(
        before: RetryGeometry,
        current: RetryGeometry,
    ) {
        assertEquals(before.bodyHeight, current.bodyHeight)
        assertEquals(before.viewportStart, current.viewportStart)
        assertEquals(before.viewportEnd, current.viewportEnd)
        assertEquals(before.bodyY, current.bodyY, 2f)
        assertEquals(before.neighborY, current.neighborY, 2f)
    }

    private data class RetryGeometry(
        val bodyY: Float,
        val bodyHeight: Float,
        val neighborY: Float,
        val first: Int,
        val offset: Int,
        val viewportStart: Int,
        val viewportEnd: Int,
        val footerSize: Int?,
        val canBackward: Boolean,
        val canForward: Boolean,
        val visibleGeometry: List<String>,
    )

    private fun stableGeometry(
        kind: String,
        phase: String,
        bodyLabel: String,
        neighborLabel: String,
    ): RetryGeometry {
        fun snapshot(): RetryGeometry {
            compose.waitForIdle()
            val body = compose.onNodeWithText(bodyLabel).fetchSemanticsNode().boundsInRoot
            val neighbor =
                compose
                    .onAllNodes(hasText(neighborLabel))
                    .fetchSemanticsNodes()
                    .singleOrNull()
                    ?.boundsInRoot
            check(body.height > 0 && neighbor != null && neighbor.height > 0) {
                "both matching bodies must remain visible: $phase $bodyLabel $body $neighborLabel $neighbor"
            }
            val list =
                workspace.detailPages.values
                    .single()
                    .position
            return compose.runOnIdle {
                check(!list.isScrollInProgress)
                val layout = list.layoutInfo
                RetryGeometry(
                    body.center.y,
                    body.height,
                    neighbor.center.y,
                    list.firstVisibleItemIndex,
                    list.firstVisibleItemScrollOffset,
                    layout.viewportStartOffset,
                    layout.viewportEndOffset,
                    layout.visibleItemsInfo.firstOrNull { it.key == "$kind-footer" }?.size,
                    list.canScrollBackward,
                    list.canScrollForward,
                    layout.visibleItemsInfo.map { "${it.key}:${it.offset}:${it.size}" },
                )
            }
        }
        val first = snapshot()
        val second = snapshot()
        assertEquals(first, second)
        println("${kind}_retry_geometry phase=$phase $second")
        return second
    }

    private fun releaseDetailResponse() {
        val url = URI.create("${model.fixtureOrigin}/fixture/detail/release").toURL()
        val request = url.openConnection() as HttpURLConnection
        try {
            request.requestMethod = "POST"
            request.connectTimeout = 2_000
            request.readTimeout = 2_000
            assertEquals(200, request.responseCode)
        } finally {
            request.disconnect()
        }
    }

    @Test
    fun firstCommentsRetryCursor() {
        openMain()
        scrollToLoaded("重试")
        val node = compose.onNodeWithText("重试").fetchSemanticsNode()
        val retry = requireNotNull(node.config[SemanticsActions.OnClick].action)
        compose.runOnIdle {
            retry.invoke()
            retry.invoke()
        }
        scrollToLoaded("评论分页样本20")
        compose.runOnIdle {
            val ids =
                workspace.detailPages.values
                    .single()
                    .comments
                    .map { it.id }
            assertEquals((8501..8520).map(Int::toString), ids)
        }
        assertEquals(
            listOf("comment_page=Hot cursor=first rejected=true", "comment_page=Hot cursor=first rejected=false"),
            commentHistory(),
        )
    }

    @Test
    fun commentSortDiscardsFailedCursor() {
        openMain()
        scrollToLoaded("加载更多")
        compose.onNodeWithText("加载更多").performClick()
        scrollToLoaded("重试")
        val node = compose.onNodeWithText("重试").fetchSemanticsNode()
        val oldRetry = requireNotNull(node.config[SemanticsActions.OnClick].action)
        scrollToLoaded("热门 ▾")
        compose.onNodeWithText("热门 ▾").performClick()
        compose.onNodeWithText("最新评论").performClick()
        scrollToLoaded("评论分页样本03")
        compose.runOnIdle { oldRetry.invoke() }
        scrollToLoaded("加载更多")
        compose.onNodeWithText("加载更多").performClick()
        scrollToLoaded("评论分页样本01")
        compose.runOnIdle {
            val ids =
                workspace.detailPages.values
                    .single()
                    .comments
                    .map { it.id }
            assertEquals((8522 downTo 8501).map(Int::toString), ids)
        }
        assertEquals(
            listOf(
                "comment_page=Hot cursor=first rejected=false",
                "comment_page=Hot cursor=8520 rejected=true",
                "comment_page=Latest cursor=first rejected=false",
                "comment_page=Latest cursor=8503 rejected=false",
            ),
            commentHistory(),
        )
    }

    private fun commentHistory() =
        ShadowLog
            .getLogsForTag("WeiboFixture")
            .map { it.msg }
            .filter { it.startsWith("comment_page=") }

    private fun verifyCommentRetry(latest: Boolean) {
        val order = if (latest) "Latest" else "Hot"
        val ids = if (latest) (8522 downTo 8501).toList() else (8501..8522).toList()
        val first = ids.take(20).map(Int::toString)
        val final = ids.map(Int::toString)
        val menu = if (latest) "最新 ▾" else "热门 ▾"
        val tag = "comment_page=$order "

        fun history() = ShadowLog.getLogsForTag("WeiboFixture").map { it.msg }.filter { it.startsWith(tag) }

        openMain()
        scrollToLoaded("热门 ▾")
        if (latest) {
            compose.onNodeWithText("热门 ▾").performClick()
            compose.onNodeWithText("最新评论").performClick()
        }
        scrollToLoaded("加载更多")
        val owner = workspace.detailPages.values.single()
        compose.runOnIdle { assertEquals(first, owner.comments.map { it.id }) }
        compose.onNodeWithText("加载更多").performClick()
        scrollToLoaded("重试")
        val before = listOf("${tag}cursor=first rejected=false", "${tag}cursor=${first.last()} rejected=true")
        assertEquals(before, history())
        compose.runOnIdle { assertEquals(first, owner.comments.map { it.id }) }
        val retryNode = compose.onNodeWithText("重试").fetchSemanticsNode()
        val retry = requireNotNull(retryNode.config[SemanticsActions.OnClick].action)
        compose.runOnIdle {
            retry.invoke()
            retry.invoke()
        }
        compose.waitUntil(5_000) { history().size > before.size }
        val expected = before + "${tag}cursor=${first.last()} rejected=false"
        assertEquals(expected, history())
        scrollToLoaded("评论分页样本${if (latest) "01" else "22"}")
        compose.runOnIdle { assertEquals(final, owner.comments.map { it.id }) }
        compose.onNodeWithText("加载更多").assertDoesNotExist()
        scrollToLoaded(menu)
        assertEquals(expected, history())
    }

    private fun verifyPageRetry(
        likes: Boolean,
        failedPage: Int,
    ) {
        val tab = if (likes) "赞 14" else "转发 14"
        val other = if (likes) "转发 14" else "赞 14"
        val prefix = if (likes) "详情赞用户" else "详情转发正文"
        val tag = "detail_page=${if (likes) "likes" else "reposts"} "

        fun row(index: Int) = prefix + index.toString().padStart(2, '0')

        fun history() = ShadowLog.getLogsForTag("WeiboFixture").map { it.msg }.filter { it.startsWith(tag) }

        openMain()
        scrollToLoaded(tab)
        compose.onNodeWithText(tab).performClick()
        if (failedPage == 2) {
            scrollToLoaded("加载更多")
            compose.onNodeWithText("加载更多").performClick()
        }
        scrollToLoaded("重试")
        val before = if (failedPage == 2) listOf("${tag}page=1 rejected=false") else emptyList()
        val failed = before + "${tag}page=$failedPage rejected=true"
        assertEquals(failed, history())
        if (failedPage == 2) {
            (1..10).forEach { scrollToLoaded(row(it)) }
            scrollToLoaded(other)
            compose.onNodeWithText(other).performClick()
            scrollToLoaded(tab)
            compose.onNodeWithText(tab).performClick()
            scrollToLoaded("重试")
            assertEquals(failed, history())
        }
        val retryNode = compose.onNodeWithText("重试").fetchSemanticsNode()
        val retry = requireNotNull(retryNode.config[SemanticsActions.OnClick].action)
        compose.runOnIdle {
            retry.invoke()
            retry.invoke()
        }
        compose.waitUntil(5_000) { history().size >= failed.size + 1 }
        assertEquals(failed + "${tag}page=$failedPage rejected=false", history())
        // Verify again after the requested rows have rendered, not just on the first response.
        val last = if (failedPage == 2) 14 else 10
        (1..last).forEach { scrollToLoaded(row(it)) }
        assertEquals(failed + "${tag}page=$failedPage rejected=false", history())
        if (failedPage == 2) compose.onNodeWithText("加载更多").assertDoesNotExist()
    }

    @Test
    fun likesRemainLoadedWhenSwitchingTabs() {
        openMain()
        openSecondPage("赞 14", "详情赞用户14")
        scrollToLoaded("转发 14")
        compose.onNodeWithText("转发 14").performClick()
        scrollToLoaded("赞 14")
        compose.onNodeWithText("赞 14").performClick()
        scrollToLoaded("详情赞用户14")
        compose.onNodeWithText("加载更多").assertDoesNotExist()
    }

    @Test
    fun likesReturnFromProfileWithSecondPageAtSamePosition() = verifyProfileReturn("赞 14", "详情赞用户14", "8214")

    @Test
    fun repostsReturnFromProfileWithSecondPageAtSamePosition() = verifyProfileReturn("转发 14", "详情转发用户14", "8314")

    @Test
    fun repostsReturnFromAdjacentDetailWithoutLosingSecondPage() {
        openMain()
        openSecondPage("转发 14", "详情转发正文14")
        val target = compose.onNodeWithText("详情转发正文14")
        val before = target.fetchSemanticsNode().boundsInRoot.top
        target.performClick()
        compose.waitUntil(5_000) { (pages.value.lastOrNull() as? AppPage.Detail)?.post?.id == "8414" }
        awaitText("详情转发正文14")
        assertNotEquals("1005", (pages.value.last() as AppPage.Detail).post.id)
        compose.runOnIdle { back() }
        awaitText("详情转发正文14")
        assertEquals(before, target.fetchSemanticsNode().boundsInRoot.top, 2f)
        assertEquals("1005", (pages.value.last() as AppPage.Detail).post.id)
    }

    private fun verifyProfileReturn(
        tab: String,
        label: String,
        uid: String,
    ) {
        openMain()
        openSecondPage(tab, label)
        val target = compose.onNodeWithText(label)
        val before = target.fetchSemanticsNode().boundsInRoot.top
        target.performClick()
        compose.waitUntil(5_000) { pages.value.lastOrNull() == AppPage.Profile(uid) }
        awaitText("用户主页")
        awaitText(label)
        compose.runOnIdle { back() }
        awaitText(label)
        assertEquals(before, target.fetchSemanticsNode().boundsInRoot.top, 2f)
        assertEquals("1005", (pages.value.last() as AppPage.Detail).post.id)
    }

    private fun openMain() {
        val selected = runBlocking { (workspace.repository.detail("1005") as WeiboResult.Success<Status>).value }
        pages.value = listOf(AppPage.Detail(selected))
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    val holder = rememberSaveableStateHolder()
                    val details = pages.value.takeLastWhile { it is AppPage.Detail }.filterIsInstance<AppPage.Detail>()
                    val profile = pages.value.lastOrNull() as? AppPage.Profile
                    if (profile != null) {
                        AppContent(
                            profile,
                            HomeTab.Feed,
                            M0State(false, true, ready = true),
                            FeedRetap(),
                            { pages.value += it },
                            ::back,
                            {},
                        )
                    }
                    details.forEachIndexed { index, detail ->
                        val id = "detail:${detail.post.id}:$index"
                        key(id) {
                            val active = index == details.lastIndex
                            val semantics = if (active) Modifier else Modifier.clearAndSetSemantics {}
                            val modifier = Modifier.fillMaxSize().then(semantics)
                            Box(modifier) {
                                holder.SaveableStateProvider(id) { DetailPane(detail, ::back, active) }
                            }
                        }
                    }
                }
            }
        }
        awaitText("微博正文")
    }

    private fun openSecondPage(
        tab: String,
        target: String,
    ) {
        scrollToLoaded(tab)
        compose.onNodeWithText(tab).performClick()
        scrollToLoaded("加载更多")
        compose.onNodeWithText("加载更多").performClick()
        scrollToLoaded(target)
        awaitText(target)
        compose.onNodeWithText("加载更多").assertDoesNotExist()
    }

    private fun scrollToLoaded(label: String) {
        val verticalList =
            hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        try {
            compose.waitUntil(5_000) {
                runCatching {
                    compose.onNode(verticalList).performScrollToNode(hasText(label, substring = true))
                }.isSuccess
            }
        } catch (failure: AssertionError) {
            throw AssertionError("Could not locate $label:\n${compose.onRoot().printToString()}", failure)
        }
    }

    private fun awaitText(label: String) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun back() {
        val removed = pages.value.last()
        pages.value = pages.value.dropLast(1)
        if (removed is AppPage.Detail) workspace.detailPages.remove(removed)?.close()
    }
}
