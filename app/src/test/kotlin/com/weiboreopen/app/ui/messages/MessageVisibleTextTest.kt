package com.weiboreopen.app.ui.messages

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.weiboreopen.app.AppSource
import com.weiboreopen.app.AppWorkspace
import com.weiboreopen.app.LocalAppWorkspace
import com.weiboreopen.app.WeiboAppViewModel
import com.weiboreopen.app.openLoopbackDatabase
import com.weiboreopen.app.ui.detail.EditHistoryDialog
import com.weiboreopen.core.MessageCategory
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageVisibleTextTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var workspace: AppWorkspace
    private lateinit var server: MockWebServer
    private lateinit var parent: CoroutineScope

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        server = MockWebServer().apply { start() }
        parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = openLoopbackDatabase(app, true)
        val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
        val source = AppSource(api, database, WeiboRepository(api, database), parent, "loopback-isolated")
        workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
    }

    @After
    fun cleanup() {
        runBlocking { workspace.source.retire().join() }
        workspace.source.database.close()
        parent.cancel()
        server.close()
    }

    @Test
    fun notificationSearchMatchesVisibleLiteralTextButNotHtmlTags() {
        server.enqueue(
            json(
                """{"ok":1,"data":{"list":[
                    {"id":9001,"user":{"id":6005,"screen_name":"通知甲"},"text_raw":"$RAW",
                    "status":{"id":1005,"text":"$RAW"}},
                    {"id":9002,"user":{"id":6004,"screen_name":"通知乙"},"text":"$RAW",
                    "status":{"id":1004,"text_raw":"$RAW"}},
                    {"id":9003,"user":{"id":6003,"screen_name":"通知丙"},"text":"$RAW",
                    "status":{"id":1000,"text":"$RAW"}}]}}""",
            ),
        )
        val result = runBlocking { workspace.repository.notifications(MessageCategory.Comments, null) }
        val rows = (result as WeiboResult.Success).value.items
        val actions = mutableListOf<MessagesAction>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    MessagesScreen(
                        MessagesUiState(
                            activeCategory = MessageCategory.Comments,
                            comments = MessageListState(items = rows),
                        ),
                        { actions.add(it) },
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("搜索").performClick()
        compose.onNodeWithText("搜索已加载消息").performTextInput("<br>")
        compose.onNodeWithText("通知甲").assertExists()
        compose.onNodeWithText("通知乙").assertExists()
        compose.onNodeWithText("通知丙").assertDoesNotExist()
        compose.onNode(hasText(RENDERED) and hasClickAction()).performClick()
        assertEquals(MessagesAction.OpenStatus("1005"), actions.last())
        compose.onNode(hasText(RAW) and hasClickAction()).performClick()
        assertEquals(MessagesAction.OpenStatus("1004"), actions.last())
    }

    @Test
    fun editHistoryDisplaysDistinctRawAndHtmlRevisions() {
        server.enqueue(
            json(
                """{"ok":1,"data":{"revisions":[
                    {"version":1,"text":"$RAW","edited_at":"Mon Nov 23 09:20:00 +0800 2026"},
                    {"version":2,"text_raw":"$RAW","edited_at":"Mon Nov 23 09:21:00 +0800 2026"}]}}""",
            ),
        )
        val result = runBlocking { workspace.repository.statusEditHistory("1005") }
        val revisions = (result as WeiboResult.Success).value.revisions
        compose.setContent {
            MaterialTheme { EditHistoryDialog(revisions, false, {}) }
        }
        val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
        revisions.forEach { revision ->
            compose.onNodeWithText("版本 ${revision.version} · ${formatter.format(revision.editedAt)}").assertExists()
        }
        compose.onNodeWithText(RENDERED).assertExists()
        compose.onNodeWithText(RAW).assertExists()
    }

    private fun json(body: String): MockResponse =
        MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private companion object {
        const val RAW = "A<br>B &amp; C"
        const val RENDERED = "A\nB & C"
    }
}
