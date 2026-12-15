package com.weiboreopen.app.ui.messages

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.AppSource
import com.weiboreopen.app.AppWorkspace
import com.weiboreopen.app.LocalAppWorkspace
import com.weiboreopen.app.WeiboAppViewModel
import com.weiboreopen.app.messageExternalUrl
import com.weiboreopen.app.messageListReadFailure
import com.weiboreopen.app.messageReadCanRetry
import com.weiboreopen.app.openLoopbackDatabase
import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.Author
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.FailureStage
import com.weiboreopen.core.MessageCategory
import com.weiboreopen.core.UnreadSummary
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DirectMessageRecoveryLinkTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var workspace: AppWorkspace
    private lateinit var server: MockWebServer
    private lateinit var parent: CoroutineScope

    @Before
    fun setupWorkspace() {
        val app = RuntimeEnvironment.getApplication()
        server = MockWebServer().apply { start() }
        parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = openLoopbackDatabase(app, true)
        val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
        val source = AppSource(api, database, WeiboRepository(api, database), parent, "loopback-isolated")
        workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
    }

    @After
    fun closeWorkspace() {
        runBlocking { workspace.source.retire().join() }
        workspace.source.database.close()
        parent.cancel()
        server.close()
    }

    @Composable
    private fun TestWorkspace(content: @Composable () -> Unit) {
        MaterialTheme { CompositionLocalProvider(LocalAppWorkspace provides workspace, content = content) }
    }

    @Test
    fun notificationOverviewKeepsCombinedLabelAndAlignsSeparateUnreadCount() {
        val unread = UnreadSummary(mentions = 12)
        val actions = mutableListOf<MessagesAction>()
        compose.setContent {
            TestWorkspace {
                Box(Modifier.width(360.dp)) {
                    MessagesScreen(MessagesUiState(unread = unread), { actions.add(it) })
                }
            }
        }

        val title = compose.onNodeWithText("@我的", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val badge = compose.onNodeWithText("12", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(title.right < badge.left)
        assertEquals(title.center.y, badge.center.y, 1f)
        compose.onNodeWithText("@我的 12").performClick()
        compose.runOnIdle { assertEquals(listOf(MessagesAction.SelectCategory(MessageCategory.Mentions)), actions) }
    }

    @Test
    fun unavailableListOffersOfficialWebAndHelpWithoutRetry() {
        val actions = mutableListOf<MessagesAction>()
        val failure = ApiResult.Failure(404, 1, "synthetic private content", FailureStage.Http)
        val expected = "当前客户端无法读取私信列表。可尝试网页版私信，或查看官方帮助。"
        compose.setContent {
            TestWorkspace {
                MessagesScreen(
                    MessagesUiState(
                        threads =
                            MessageListState(
                                error = messageListReadFailure(failure),
                                retryAllowed = messageReadCanRetry(failure),
                            ),
                    ),
                    { actions.add(it) },
                )
            }
        }
        compose.onNodeWithText(expected).assertExists()
        val title = compose.onNodeWithText(expected).fetchSemanticsNode().boundsInRoot
        val recovery = compose.onNodeWithText("打开微博网页版私信").fetchSemanticsNode().boundsInRoot
        val help = compose.onNodeWithText("查看官方私信帮助").fetchSemanticsNode().boundsInRoot
        assertEquals(title.center.x, recovery.center.x, 2f)
        assertEquals(title.center.x, help.center.x, 2f)
        org.junit.Assert.assertTrue(title.bottom <= recovery.top && recovery.bottom <= help.top)
        compose.onNodeWithText("暂时没有私信会话").assertDoesNotExist()
        compose.onNodeWithText("重试").assertDoesNotExist()
        compose.onNodeWithText("打开微博网页版私信").performClick()
        compose.onNodeWithText("查看官方私信帮助").performClick()
        compose.runOnIdle {
            assertEquals(
                listOf("https://weibo.com/messages", "https://kefu.weibo.com/faqdetail?id=14577"),
                actions.map(::messageExternalUrl),
            )
        }
    }

    @Test
    fun retryableErrorKeepsRetryAndHealthyListDoesNotShowRecovery() {
        val actions = mutableListOf<MessagesAction>()
        val failure = ApiResult.Failure(503, 1, "synthetic temporary failure", FailureStage.Http)
        var state by mutableStateOf(
            MessagesUiState(
                threads =
                    MessageListState(
                        error = messageListReadFailure(failure),
                        retryAllowed = messageReadCanRetry(failure),
                    ),
            ),
        )
        val thread = DirectMessageThread(Author("fixture-peer", "合成会话", null), "合成消息", null)
        compose.setContent {
            TestWorkspace { MessagesScreen(state, { actions.add(it) }) }
        }
        compose.onNodeWithText("重试").performClick()
        compose.onNodeWithText("打开微博网页版私信").performClick()
        compose.runOnIdle {
            assertEquals(
                listOf(MessagesAction.Refresh(MessageCategory.DirectMessages), MessagesAction.OpenDirectMessageWeb),
                actions,
            )
            state = MessagesUiState(threads = MessageListState(items = listOf(thread)))
        }
        compose.onNodeWithText("打开微博网页版私信").assertDoesNotExist()
        compose.onNodeWithText("合成会话").performClick()
        compose.runOnIdle {
            assertEquals(MessagesAction.OpenThread(thread), actions.last())
            state = MessagesUiState()
        }
        compose.onNodeWithText("暂时没有私信会话").assertExists()
        compose.onNodeWithText("打开微博网页版私信").assertDoesNotExist()
    }
}
