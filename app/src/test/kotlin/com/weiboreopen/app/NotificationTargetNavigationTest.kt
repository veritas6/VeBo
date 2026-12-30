package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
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
class NotificationTargetNavigationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var model: WeiboAppViewModel
    private val shown = mutableStateOf(false)

    @After
    fun cleanup() {
        compose.runOnIdle { shown.value = false }
        compose.waitForIdle()
        if (::model.isInitialized) {
            val job = model.viewModelScope.coroutineContext[Job]
            compose.runOnIdle { model.viewModelScope.cancel() }
            compose.waitUntil(8_000) {
                shadowOf(Looper.getMainLooper()).idle()
                job?.isCompleted == true
            }
        }
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
    }

    @Test
    fun malformedCommentsDoNotPreventHealthyLikesNavigation() {
        start("notifications-mixed")
        compose.awaitText("暂时无法读取消息", timeoutMillis = 8_000)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(hasText("赞", substring = true) and hasClickAction()).performClick()
        compose.awaitText("点赞分页样本1", timeoutMillis = 8_000)
        compose.awaitText("点赞分页样本2", timeoutMillis = 8_000)
        val position = rowTop("点赞分页样本2")
        openTarget(1, "一段长文的开头")
        compose.awaitText("点赞分页样本2", timeoutMillis = 8_000)
        assertEquals(position, rowTop("点赞分页样本2"), 2f)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(hasText("评论", substring = true) and hasClickAction()).performClick()
        compose.awaitText("暂时无法读取消息", timeoutMillis = 8_000)
    }

    @Test
    fun missingAndBlankExcerptsOpenTheirOwnStatusAndReturnToSameRows() {
        start("notifications-target-entry")
        compose.awaitText("无摘要通知甲", timeoutMillis = 8_000)
        compose.awaitText("空摘要通知乙", timeoutMillis = 8_000)
        val before = requests()
        openTarget(0, "两段 AVC 测试画面")
        assertOriginalRows(before)
        openTarget(1, "一段长文的开头")
        assertOriginalRows(before)
    }

    @Test
    fun authorEntryStillOpensCorrectProfile() {
        start("notifications-target-entry")
        compose.awaitText("无摘要通知甲", timeoutMillis = 8_000)
        compose.awaitText("空摘要通知乙", timeoutMillis = 8_000)
        val before = requests()
        assertEquals(1, before.size)
        val api = requireNotNull(model.source.value).api
        assertEquals("6005", runBlocking { (api.currentUserId() as WeiboResult.Success).value })
        val position = rowTop("无摘要通知甲")
        compose.onNodeWithText("通知作者甲").performClick()
        compose.awaitText("离线影像笔记", timeoutMillis = 8_000)
        compose.awaitText("合成用户，用于离线验收。", timeoutMillis = 8_000)
        compose.onNodeWithText("微博正文").assertDoesNotExist()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertOriginalRows(before)
        assertEquals(position, rowTop("无摘要通知甲"), 2f)
        compose.onNodeWithText("合成用户，用于离线验收。").assertDoesNotExist()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.awaitText("私信", substring = true, timeoutMillis = 8_000)
        compose.onNodeWithText("无摘要通知甲").assertDoesNotExist()
        assertEquals(before, requests())
    }

    @Test
    fun otherAuthorReturnRetainsQueryAndScrolledPosition() {
        start("notifications-author-return")
        compose.awaitText("回返定位样本", substring = true, timeoutMillis = 8_000)
        val verticalList =
            hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        compose.onNode(verticalList).performScrollToIndex(0)
        compose.awaitText("回返定位样本1", timeoutMillis = 8_000)
        val before = requests()
        assertEquals(1, before.size)
        compose.onNodeWithContentDescription("搜索").performClick()
        compose.onNodeWithText("搜索已加载消息").performTextInput("回返定位")
        compose.onNode(verticalList).performScrollToIndex(8)
        val target = compose.onNodeWithText("回返定位样本9")
        target.assertExists()
        val y = target.fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithText("回返作者9").performClick()
        compose.awaitText("离线编辑部", timeoutMillis = 8_000)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.awaitText("回返定位样本9", timeoutMillis = 8_000)
        compose.onNodeWithText("回返定位").assertExists()
        assertEquals(y, target.fetchSemanticsNode().boundsInRoot.top, 2f)
        assertEquals(before, requests())
    }

    @Test
    fun lastMutedNotificationRestoresNormalListWithoutReloading() {
        start("notifications-target-entry")
        compose.awaitText("无摘要通知甲", timeoutMillis = 8_000)
        val before = requests()
        muteTarget(0, "两段 AVC 测试画面")
        compose.awaitText("空摘要通知乙", timeoutMillis = 8_000)
        compose.onNodeWithText("无摘要通知甲").assertDoesNotExist()
        compose.onNodeWithContentDescription("筛选").performClick()
        compose.awaitText("无摘要通知甲", timeoutMillis = 8_000)
        compose.onNodeWithText("恢复此微博消息").performClick()
        assertNormalNotifications(before)
    }

    @Test
    fun restoringOneOfTwoMutedNotificationsKeepsManagementUntilLastRestored() {
        start("notifications-target-entry")
        compose.awaitText("无摘要通知甲", timeoutMillis = 8_000)
        val before = requests()
        muteTarget(0, "两段 AVC 测试画面")
        muteTarget(0, "一段长文的开头")
        compose.onNodeWithContentDescription("筛选").performClick()
        compose.awaitText("无摘要通知甲", timeoutMillis = 8_000)
        compose.awaitText("空摘要通知乙", timeoutMillis = 8_000)
        compose.onAllNodes(hasText("恢复此微博消息"))[0].performClick()
        compose.awaitText("空摘要通知乙", timeoutMillis = 8_000)
        compose.onNodeWithText("无摘要通知甲").assertDoesNotExist()
        compose.onNodeWithText("已屏蔽的微博消息（本机）").assertExists()
        compose.onNodeWithContentDescription("筛选").assertExists()
        compose.onNodeWithText("恢复此微博消息").performClick()
        assertNormalNotifications(before)
    }

    @Test
    fun lastMutedNotificationRestoredFromDetailAlsoExitsManagement() {
        start("notifications-target-entry")
        compose.awaitText("无摘要通知甲", timeoutMillis = 8_000)
        val before = requests()
        muteTarget(0, "两段 AVC 测试画面")
        compose.awaitText("空摘要通知乙", timeoutMillis = 8_000)
        compose.onNodeWithContentDescription("筛选").performClick()
        compose.awaitText("无摘要通知甲", timeoutMillis = 8_000)
        compose.onNodeWithText("查看原微博").performClick()
        compose.awaitText("两段 AVC 测试画面", substring = true, timeoutMillis = 8_000)
        compose.onNodeWithContentDescription("更多").performClick()
        compose.awaitText("恢复此微博消息（本机）", timeoutMillis = 8_000)
        compose.onNodeWithText("恢复此微博消息（本机）").performClick()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertNormalNotifications(before)
        muteTarget(0, "两段 AVC 测试画面")
        compose.awaitText("空摘要通知乙", timeoutMillis = 8_000)
        compose.onNodeWithText("无摘要通知甲").assertDoesNotExist()
        compose.onNodeWithText("已屏蔽的微博消息（本机）").assertDoesNotExist()
        assertEquals(before, requests())
    }

    private fun rowTop(label: String): Float =
        compose
            .onNodeWithText(label)
            .fetchSemanticsNode()
            .boundsInRoot.top

    private fun muteTarget(
        index: Int,
        body: String,
    ) {
        compose.onAllNodes(hasText("查看原微博") and hasClickAction())[index].performClick()
        compose.awaitText(body, substring = true, timeoutMillis = 8_000)
        compose.onNodeWithContentDescription("更多").performClick()
        compose.awaitText("屏蔽此微博消息（本机）", timeoutMillis = 8_000)
        compose.onNodeWithText("屏蔽此微博消息（本机）").performClick()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    }

    private fun assertNormalNotifications(before: List<String>) {
        assertOriginalRows(before)
        compose.onNodeWithText("已屏蔽的微博消息（本机）").assertDoesNotExist()
        compose.onNodeWithText("恢复此微博消息").assertDoesNotExist()
    }

    @Test
    fun existingExcerptRemainsSingleEntryAndAbsentTargetDoesNotOfferAnAction() {
        start("notifications-target-control")
        compose.awaitText("独立原博摘要甲", timeoutMillis = 8_000)
        compose.awaitText("无目标通知乙", timeoutMillis = 8_000)
        compose.awaitText("空目标通知丙", timeoutMillis = 8_000)
        compose.onAllNodes(hasText("查看原微博") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText("独立原博摘要甲") and hasClickAction()).assertCountEquals(1)
        compose.onAllNodes(hasText("无目标通知乙") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasText("空目标通知丙") and hasClickAction()).assertCountEquals(0)
        compose.onNodeWithText("独立原博摘要甲").performClick()
        compose.awaitText("微博正文", timeoutMillis = 8_000)
        compose.awaitText("两段 AVC 测试画面", substring = true, timeoutMillis = 8_000)
        val before = requests()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.awaitText("有摘要通知甲", timeoutMillis = 8_000)
        compose.awaitText("无目标通知乙", timeoutMillis = 8_000)
        compose.awaitText("空目标通知丙", timeoutMillis = 8_000)
        compose.onNodeWithText("微博正文").assertDoesNotExist()
        assertEquals(before, requests())
    }

    @Test
    fun laterAuthorNavigationWinsOverHeldStatusResponse() {
        val statusJob = openHeldStatus()
        val before = requests()
        compose.onNodeWithText("通知作者甲").performClick()
        compose.awaitText("用户主页", timeoutMillis = 8_000)
        compose.onNodeWithText("微博正文").assertDoesNotExist()
        releaseStatus()
        awaitStatusJob(statusJob)
        compose.onNodeWithText("微博正文").assertDoesNotExist()
        compose.awaitText("合成用户，用于离线验收。", timeoutMillis = 8_000)
        compose.waitForIdle()
        compose.onNodeWithText("微博正文").assertDoesNotExist()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertOriginalRows(before)
    }

    @Test
    fun firstLongNotificationPageShowsFirstRowWhenResponseArrives() {
        start("notifications-author-return-held", detailPages = true)
        awaitHoldPhase("started", "notification_first")
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("正在加载消息")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("正在加载消息").assertIsDisplayed()
        println("notification first held:\n${compose.onRoot().printToString()}")
        compose.onNodeWithText("回返定位样本1").assertDoesNotExist()
        releaseStatus("notification_first")
        compose.awaitText("回返定位样本", substring = true, timeoutMillis = 8_000)
        println("notification first released:\n${compose.onRoot().printToString()}")
        compose.onNodeWithText("回返定位样本1").assertIsDisplayed()
        compose.onNodeWithText("查询排除对照").assertDoesNotExist()
        assertEquals(1, requests().size)
    }

    @Test
    fun heldStatusStillOpensNormallyWithoutLaterNavigation() {
        val statusJob = openHeldStatus()
        val before = requests()
        releaseStatus()
        awaitStatusJob(statusJob)
        check(!statusJob.isCancelled)
        compose.awaitText("微博正文", timeoutMillis = 8_000)
        compose.awaitText("两段 AVC 测试画面", substring = true, timeoutMillis = 8_000)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertOriginalRows(before)
    }

    @Test
    fun leavingMessageTabDiscardsOldCategorySearch() {
        start("notifications-target-entry")
        compose.awaitText("无摘要通知甲", timeoutMillis = 8_000)
        compose.onNodeWithContentDescription("搜索").performClick()
        compose.onNodeWithText("搜索已加载消息").performTextInput("无摘要通知甲")
        compose.onNodeWithText("空摘要通知乙").assertDoesNotExist()
        compose.onNode(hasText("微博") and hasClickAction()).performClick()
        compose.awaitText("全部关注 ▾", timeoutMillis = 8_000)
        compose.onNode(hasText("消息") and hasClickAction()).performClick()
        compose.awaitText("合成会话消息", timeoutMillis = 8_000)
        compose.onNodeWithText("搜索已加载消息").assertDoesNotExist()
        compose.onNodeWithText("无摘要通知甲").assertDoesNotExist()
    }

    private fun openHeldStatus(): Job {
        start("notifications-target-held", detailPages = true)
        compose.awaitText("无摘要通知甲", timeoutMillis = 8_000)
        compose.awaitText("空摘要通知乙", timeoutMillis = 8_000)
        assertEquals(1, requests().size)
        val root = requireNotNull(requireNotNull(model.source.value).scope.coroutineContext[Job])
        val existing = compose.runOnIdle { root.jobTree().toSet() }
        compose.onAllNodes(hasText("查看原微博") and hasClickAction())[0].performClick()
        awaitHoldPhase("started")
        compose.onNodeWithText("无摘要通知甲").assertExists()
        return compose.runOnIdle {
            existing
                .flatMap { it.children.toList() }
                .filter { it !in existing && it.isActive }
                .distinct()
                .single()
        }
    }

    private fun Job.jobTree(): Sequence<Job> = sequenceOf(this) + children.flatMap { it.jobTree() }

    private fun awaitStatusJob(job: Job) {
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            job.isCompleted
        }
    }

    private fun releaseStatus(label: String = "notification_status") {
        val url = URI.create("${model.fixtureOrigin}/fixture/detail/release").toURL()
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 2_000
            connection.readTimeout = 2_000
            assertEquals(200, connection.responseCode)
        } finally {
            connection.disconnect()
        }
        awaitHoldPhase("released", label)
    }

    private fun awaitHoldPhase(
        phase: String,
        label: String = "notification_status",
    ) {
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ShadowLog.getLogsForTag("WeiboFixture").any { it.msg == "${label}_retry_hold=$phase" }
        }
    }

    private fun start(
        selector: String,
        detailPages: Boolean = false,
    ) {
        val app = RuntimeEnvironment.getApplication()
        compose.runOnIdle {
            model =
                ViewModelProvider(
                    compose.activity,
                    ViewModelProvider.AndroidViewModelFactory(app),
                )[WeiboAppViewModel::class.java]
            model.initialize(true, true, FixtureReadOptions(readFailure = selector, detailPages = detailPages))
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready)
        val source = requireNotNull(model.source.value)
        val state = model.state.value
        compose.setContent { MaterialTheme { if (shown.value) WeiboApp(model, source, state) } }
        compose.runOnIdle { shown.value = true }
        compose.awaitText("全部关注 ▾", timeoutMillis = 8_000)
        compose.waitForIdle()
        compose.onNode(hasText("消息") and hasClickAction()).performClick()
        compose.awaitText("私信", timeoutMillis = 8_000)
        compose.awaitText("评论", substring = true, timeoutMillis = 8_000)
        compose.onNode(hasText("评论", substring = true) and hasClickAction()).performClick()
    }

    private fun openTarget(
        index: Int,
        body: String,
    ) {
        val buttons = compose.onAllNodes(hasText("查看原微博") and hasClickAction())
        buttons.assertCountEquals(2)
        buttons[index].performClick()
        compose.awaitText("微博正文", timeoutMillis = 8_000)
        compose.awaitText(body, substring = true, timeoutMillis = 8_000)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    }

    private fun assertOriginalRows(before: List<String>) {
        compose.awaitText("无摘要通知甲", timeoutMillis = 8_000)
        compose.awaitText("空摘要通知乙", timeoutMillis = 8_000)
        compose.onNodeWithText("微博正文").assertDoesNotExist()
        compose.onNodeWithText("评论", substring = true).assertExists()
        assertEquals(before, requests())
    }

    private fun requests(): List<String> =
        ShadowLog
            .getLogsForTag("WeiboFixture")
            .map { it.msg }
            .filter { it.startsWith("notification_page=Comments ") }
}
