package com.weiboreopen.app

import android.content.ClipboardManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.app.ui.components.RichTextActions
import com.weiboreopen.app.ui.components.StatusCard
import com.weiboreopen.app.ui.components.StatusMoreCapabilities
import com.weiboreopen.app.ui.components.StatusMoreSheet
import com.weiboreopen.app.ui.detail.CommentFloorItem
import com.weiboreopen.app.ui.detail.CommentInteractions
import com.weiboreopen.app.ui.detail.DetailCommentActions
import com.weiboreopen.app.ui.detail.SubFloorSheet
import com.weiboreopen.app.ui.detail.SubFloorUiState
import com.weiboreopen.core.Status
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
class StatusBodyFidelityTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun repostCardRendersEachPictureUnderItsOwnText() {
        val payload =
            Json.parseToJsonElement(
                """{"id":1,"text_raw":"截图 http://t.cn/P",
                "url_struct":[{"short_url":"https://t.cn/P","pic_infos":{"a":{"url":"//wx1.sinaimg.cn/a"}}}],
                "retweeted_status":{"id":2,"text":"原文 <a href='https://t.cn/B'>查看图片</a>",
                "url_struct":[{"short_url":"http://t.cn/B","pic_url":"//wx1.sinaimg.cn/b"}]}}""",
            )
        val post = requireNotNull(WeiboPayloads().status(payload))
        val item = runBlocking { post.toCardItem(emptyMap()) }
        val quote = (item.quote as com.weiboreopen.app.ui.components.StatusQuote.Visible).status
        assertEquals("截图", item.spans.joinToString("") { it.text })
        assertEquals("原文", quote.spans.joinToString("") { it.text })
        assertEquals(post.media.single(), item.media.single())
        assertEquals(requireNotNull(post.repost).media.single(), quote.media.single())
    }

    @Test
    fun repostCardHidesCompicAndHoistedVideoLinksWhileShowingRepostPicture() {
        val compic = "https://photo.weibo.com/h5/comment/compic_id/1022:2305970123456789abcdef0123456789"
        val payload =
            Json.parseToJsonElement(
                """{"id":10,"text_raw":"这样看，的确更帅了 http://t.cn/AXPic //@原博:转发",
                "url_struct":[
                  {"short_url":"http://t.cn/AXPic","url_title":"查看图片","ori_url":"$compic"},
                  {"short_url":"http://t.cn/AXVid","long_url":"https://video.weibo.com/show?fid=1034:555"}
                ],
                "retweeted_status":{"id":20,"text_raw":"帮我看一下这个锅是不是歪了 http://t.cn/AXVid",
                  "page_info":{"type":"video","object_id":"1034:555",
                    "media_info":{"stream_url":"//f.weibocdn.com/v.mp4"}}}}""",
            )
        val post = requireNotNull(WeiboPayloads().status(payload))
        val item = runBlocking { post.toCardItem(emptyMap()) }
        val quote = (item.quote as com.weiboreopen.app.ui.components.StatusQuote.Visible).status
        assertEquals("这样看，的确更帅了  //@原博:转发", item.spans.joinToString("") { it.text })
        assertEquals(
            listOf(
                com.weiboreopen.core.PostMedia
                    .Picture(compic, null, null, null),
            ),
            item.media,
        )
        assertEquals("帮我看一下这个锅是不是歪了", quote.spans.joinToString("") { it.text })
        assertEquals(1, quote.media.size)
    }

    @Test
    fun rawComparisonCharactersAreNotHtml() = verifyDiskBody("text_raw", "1 < 2, 3 > 2", "1 < 2, 3 > 2")

    @Test
    fun rawMarkupAndEntitiesRemainLiteral() = verifyDiskBody("text_raw", "A<br>B &amp; C", "A<br>B &amp; C")

    @Test
    fun sameLiteralTextFromHtmlUsesHtmlInterpretation() = verifyDiskBody("text", "A<br>B &amp; C", "A\nB & C")

    @Test
    fun htmlMarkupAndEntitiesAreDecodedOnlyOnce() = verifyDiskBody("text", HTML, EXPECTED_HTML)

    @Test
    fun expandedHtmlSurvivesRawPreviewRefreshAndDiskReopen() =
        verifyDiskBody("text", HTML, EXPECTED_HTML, expanded = true)

    @Test
    fun rawParentAndHtmlReplyRemainDistinctInPreviewAndFloor() {
        val payload =
            Json.parseToJsonElement(
                """{"ok":1,"data":[{"id":301,"user":{"id":6005,"screen_name":"父评论"},"text_raw":"A<br>B &amp; C",
                    "text":"不得替换原文","comments":[{"id":401,"user":{"id":6004,"screen_name":"子回复"},
                    "text":"A<br>B &amp; C"}],"total_number":1}]}""",
            )
        val floor =
            runBlocking {
                WeiboPayloads()
                    .comments(payload)
                    .comments
                    .single()
                    .toCommentItem(emptyMap())
            }
        val opened = mutableStateOf(false)
        val actions =
            CommentInteractions(
                RichTextActions({}, {}, {}),
                DetailCommentActions({}, {}, {}, { _, _ -> }, { opened.value = true }, {}, {}),
                {},
            )
        compose.setContent {
            MaterialTheme {
                if (opened.value) {
                    SubFloorSheet(floor, SubFloorUiState(floor.id), actions)
                } else {
                    CommentFloorItem(floor, actions, showPreviews = true)
                }
            }
        }
        val raw = "A<br>B &amp; C"
        val html = "A\nB & C"
        val preview = bodyCounts(raw, html)
        compose.onNodeWithText("查看全部 1 条回复").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("评论回复")).fetchSemanticsNodes().isNotEmpty() }
        val thread = bodyCounts(raw, html)
        assertEquals(listOf(1, 1), preview)
        assertEquals(listOf(1, 1), thread)
    }

    private fun bodyCounts(vararg bodies: String): List<Int> =
        bodies.map { compose.onAllNodesWithText(it, useUnmergedTree = true).fetchSemanticsNodes().size }

    private fun verifyDiskBody(
        field: String,
        input: String,
        expected: String,
        expanded: Boolean = false,
    ) {
        val app = RuntimeEnvironment.getApplication()
        val name = "body-fidelity.db"
        MockWebServer().use { server ->
            val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
            val first = WeiboDatabase.open(app, name)
            try {
                storeBody(server, WeiboRepository(api, first), field, input, expanded)
            } finally {
                first.close()
            }
            val reopened = WeiboDatabase.open(app, name)
            val parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val repo = WeiboRepository(api, reopened)
                val post = runBlocking { requireNotNull(repo.observeStatus("8901").first()) }
                assertEquals(expanded, post.details.isLongTextExpanded)
                val source = AppSource(api, reopened, repo, parent, "loopback-isolated")
                try {
                    val workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
                    verifyDisplayAndCopy(workspace, post, expected)
                    assertEquals(if (expanded) 4 else 1, server.requestCount)
                } finally {
                    runBlocking { source.retire().join() }
                }
            } finally {
                parent.cancel()
                reopened.close()
                app.deleteDatabase(name)
            }
        }
    }

    private fun storeBody(
        server: MockWebServer,
        repository: WeiboRepository,
        field: String,
        input: String,
        expanded: Boolean,
    ) = runBlocking {
        if (expanded) {
            val preview = status("text_raw", "未展开预览", expanded = true)
            val page = envelope(buildJsonObject { put("statuses", buildJsonArray { add(preview) }) })
            server.enqueue(MockResponse().setBody(page))
            assertTrue(repository.refresh(HOME_FEED) is WeiboResult.Success)
            server.enqueue(MockResponse().setBody(envelope(preview)))
            val full = envelope(buildJsonObject { put("longTextContent", input) })
            server.enqueue(MockResponse().setBody(full))
            assertTrue(repository.detail("8901") is WeiboResult.Success)
            server.enqueue(MockResponse().setBody(page))
            assertTrue(repository.refresh(HOME_FEED) is WeiboResult.Success)
        } else {
            server.enqueue(MockResponse().setBody(envelope(status(field, input))))
            assertTrue(repository.detail("8901") is WeiboResult.Success)
        }
    }

    private fun verifyDisplayAndCopy(
        workspace: AppWorkspace,
        post: Status,
        expected: String,
    ) {
        val item = runBlocking { post.toCardItem(emptyMap()) }
        val rendered = item.spans.joinToString("") { it.text }
        val clipboard = requireNotNull(workspace.context.getSystemService(ClipboardManager::class.java))
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    StatusCard(item, workspace.cardActions(post))
                    if (workspace.moreSheetPost != null) {
                        StatusMoreSheet(
                            item,
                            StatusMoreCapabilities(),
                            { workspace.handleStatusMoreAction(post, item, false, it) },
                            { workspace.moreSheetPost = null },
                        )
                    }
                }
            }
        }
        compose.onNodeWithText(rendered, useUnmergedTree = true).assertExists()
        compose.runOnIdle { clipboard.clearPrimaryClip() }
        compose.onNodeWithContentDescription("更多").performClick()
        compose.onNodeWithText("复制正文").performClick()
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        val copied =
            compose.runOnIdle {
                clipboard.primaryClip
                    ?.getItemAt(0)
                    ?.text
                    ?.toString()
            }
        assertEquals(listOf(expected, expected), listOf(rendered, copied))
        assertEquals(expected, post.targetSummary())
    }

    private fun status(
        field: String,
        input: String,
        expanded: Boolean = false,
    ) = buildJsonObject {
        put("id", 8901)
        put("mblogid", "8901")
        val user =
            buildJsonObject {
                put("id", 8902)
                put("screen_name", "离线正文样本")
            }
        put("user", user)
        put(field, input)
        if (field == "text_raw") put("text", "<b>不得替换原文</b>")
        if (expanded) {
            put("isLongText", true)
            put("edit_count", 1)
        }
    }

    private fun envelope(data: JsonObject): String =
        buildJsonObject {
            put("ok", 1)
            put("data", data)
        }.toString()

    private companion object {
        const val EXPECTED_HTML = "A\nB & C <br> https://example.test/item [期待]"
        const val HTML =
            "A<br>B &amp; C &lt;br&gt; " +
                "<a href='https://example.test/item'>https://example.test/item</a> " +
                "<img alt='[期待]' src='https://face.t.sinajs.cn/test.png'/>"
    }
}
