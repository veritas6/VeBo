package com.weiboreopen.app.ui.messages

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import com.weiboreopen.app.AppSource
import com.weiboreopen.app.AppWorkspace
import com.weiboreopen.app.DirectChatPane
import com.weiboreopen.app.LocalAppWorkspace
import com.weiboreopen.app.WeiboAppViewModel
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.ReaderStyle
import com.weiboreopen.app.openLoopbackDatabase
import com.weiboreopen.core.Author
import com.weiboreopen.core.DirectMessageEntry
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.LoopbackFixtureServer
import com.weiboreopen.core.MediaReadingPreferences
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
@OptIn(ExperimentalTestApi::class)
class DirectMessageChatInputTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun acceptedSendWarnsInlineUntilHistoryRecoversWithoutResending() {
        val app = RuntimeEnvironment.getApplication()
        val body = "synthetic accepted message"
        val warning = "私信已发送，但暂时无法刷新会话；请勿重复发送"
        val readError = "暂时无法加载私信记录"
        LoopbackFixtureServer(app.assets).use { server ->
            val database = openLoopbackDatabase(app, true)
            val api = WeiboAjaxClient(server.origin, allowLoopback = true)
            val source =
                AppSource(
                    api,
                    database,
                    WeiboRepository(api, database),
                    CoroutineScope(Dispatchers.Main.immediate),
                    "loopback-isolated",
                )
            val workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
            try {
                val threads = runBlocking { api.directMessageThreads() }
                val peer = (threads as WeiboResult.Success<List<DirectMessageThread>>).value.first().peer
                server.failOnce("dm-after-send-history")
                compose.setContent {
                    MaterialTheme {
                        CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                            DirectChatPane(peer) {}
                        }
                    }
                }
                awaitText("合成会话消息")
                compose.onNodeWithContentDescription("私信内容").performTextInput(body)
                compose.onNodeWithText("发送").performClick()
                awaitText(readError)
                compose.onNodeWithText(warning).assertIsDisplayed()
                compose.onNodeWithText("写私信…").assertExists()
                compose.onAllNodesWithText(body).assertCountEquals(0)
                server.failOnce("dm-history")
                compose.onNodeWithText("重试").performClick()
                awaitText(readError)
                compose.onNodeWithText(warning).assertIsDisplayed()
                compose.onNodeWithText("重试").performClick()
                awaitText(body)
                compose.onAllNodesWithText(body).assertCountEquals(1)
                compose.onNodeWithText(warning).assertDoesNotExist()
                compose.onNodeWithText("重试").assertDoesNotExist()
            } finally {
                runBlocking { source.retire().join() }
                database.close()
            }
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun reopeningSavedConversationAfterEnterPreferenceChangePreservesDraftAndSendsOnlyOnAction() {
        val peer = Author("offline-peer", "离线会话", null)
        var open by mutableStateOf(true)
        var enterSends by mutableStateOf(false)
        var sentCount by mutableStateOf(0)
        val sent = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                val holder = rememberSaveableStateHolder()
                if (open) {
                    holder.SaveableStateProvider(peer.id) {
                        val style =
                            ReaderStyle(mediaReading = MediaReadingPreferences(directMessageEnterSends = enterSends))
                        CompositionLocalProvider(LocalReaderStyle provides style) {
                            DirectMessageChatScreen(
                                peer = peer,
                                messages = emptyList(),
                                loading = false,
                                sending = false,
                                sentCount = sentCount,
                                error = null,
                                readError = null,
                                onRetry = null,
                                onSend = {
                                    sent += it
                                    sentCount++
                                },
                                onBack = {},
                            )
                        }
                    }
                }
            }
        }
        val input = compose.onNodeWithContentDescription("私信内容")
        input.performTextInput("retained draft")
        compose.runOnIdle { open = false }
        input.assertDoesNotExist()
        compose.runOnIdle { enterSends = true }
        compose.runOnIdle { open = true }
        input.assertTextContains("retained draft")
        compose.runOnIdle { assertEquals(emptyList<String>(), sent) }
        input.performClick()
        input.performImeAction()
        compose.runOnIdle { assertEquals(listOf("retained draft"), sent) }
        input.performTextInput("another draft")
        compose.runOnIdle { open = false }
        input.assertDoesNotExist()
        compose.runOnIdle { enterSends = false }
        compose.runOnIdle { open = true }
        input.assertTextContains("another draft")
        input.performTextReplacement("another draft more")
        input.performKeyInput { pressKey(Key.Enter) }
        input.performTextInput("next line")
        input.assertTextContains("another draft more\nnext line")
        compose.runOnIdle { assertEquals(listOf("retained draft"), sent) }
    }

    @Test
    fun linkBubbleOpensOnlyOnTapAndLongPressCopiesTheUnchangedMessage() {
        val incoming = "http://t.cn/fixture"
        val opened = mutableListOf<String>()
        var copied = ""
        compose.setContent {
            MaterialTheme {
                DirectMessageChatScreen(
                    peer = Author("service", "活动通知", null),
                    messages =
                        listOf(
                            DirectMessageEntry("1", "service", incoming, null, false),
                            DirectMessageEntry("2", "service", "详情 https://example.org/news。", null, false),
                        ),
                    loading = false,
                    sending = false,
                    sentCount = 0,
                    error = null,
                    readError = null,
                    onRetry = null,
                    onSend = {},
                    onBack = {},
                    onOpenLink = { opened.add(it) },
                    onCopyMessage = { copied = it },
                    onDeleteMessage = {},
                )
            }
        }
        compose.onNodeWithText("微博短链接").assertDoesNotExist()
        val link = compose.onNodeWithText(incoming)
        link.performTouchInput { click() }
        link.performTouchInput { longClick() }
        compose.onNodeWithText("删除消息").assertExists()
        compose.onNodeWithText("复制").performClick()
        compose.runOnIdle {
            assertEquals(incoming, copied)
            assertEquals(listOf("https://t.cn/fixture"), opened)
        }
        val mixed = compose.onNodeWithText("详情 https://example.org/news。")
        mixed.performTouchInput { click(centerLeft) }
        mixed.performTouchInput { click(center) }
        mixed.performTouchInput { longClick(center) }
        compose.onNodeWithText("复制").performClick()
        compose.runOnIdle {
            assertEquals("详情 https://example.org/news。", copied)
            assertEquals(listOf("https://t.cn/fixture", "https://example.org/news"), opened)
        }
    }

    @Test
    fun emptyOfficialThreadShowsSummaryBubbleWithNormalizedHttpsLinkAndActions() {
        val peer = Author("official-hot", "热搜简报", null)
        val summary =
            DirectMessageThread(
                peer = peer,
                lastText = "http://t.cn/AXQUCKkG",
                updatedAt = java.time.Instant.ofEpochSecond(1_765_757_100L),
                unreadCount = 4,
            )
        var openedLink: String? = null
        var webOpened = false
        var copiedText: String? = null
        compose.setContent {
            MaterialTheme {
                DirectMessageChatScreen(
                    peer = peer,
                    messages = emptyList(),
                    loading = false,
                    sending = false,
                    sentCount = 0,
                    error = null,
                    readError = null,
                    onRetry = null,
                    onSend = {},
                    onBack = {},
                    fallbackSummary = summary,
                    onCopyMessage = { copiedText = it },
                    onOpenLink = { openedLink = it },
                    onOpenWebMessages = { webOpened = true },
                    onDeleteMessage = {},
                )
            }
        }
        compose.onNodeWithText("最新消息摘要").assertDoesNotExist()
        compose.onNodeWithText("未返回更多历史记录").assertIsDisplayed()
        compose.onNodeWithText("还没有聊天记录，打个招呼吧。").assertDoesNotExist()
        compose.onNodeWithText("网页版查看").assertDoesNotExist()
        val bubble = compose.onNodeWithText(summary.lastText)
        bubble.performTouchInput { click() }
        bubble.performTouchInput { longClick() }
        compose.onNodeWithText("删除消息").assertDoesNotExist()
        compose.onNodeWithText("网页版查看").performClick()
        bubble.performTouchInput { longClick() }
        compose.onNodeWithText("复制").performClick()
        compose.runOnIdle {
            assertEquals("https://t.cn/AXQUCKkG", openedLink)
            assertEquals(true, webOpened)
            assertEquals("http://t.cn/AXQUCKkG", copiedText)
        }
    }
}
