package com.weiboreopen.app

import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.app.ui.components.StatusCard
import com.weiboreopen.core.Status
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatusLinkRoutingTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun repostInlineWeiboStatusLinkOpensNativeDetailInsteadOfBrowser() {
        val linkedTarget =
            """{"id":8910,"mblogid":"TombPost1","user":{"id":6010,"screen_name":"tombkeeper"},""" +
                """"text_raw":"炸弹项圈理论原文"}"""
        val outer =
            """
            {
              "id": 8901,
              "mblogid": "RepostA",
              "user": {"id": 6005, "screen_name": "魔法师蛋小丁"},
              "text_raw": "http://t.cn/AXTomb",
              "url_struct": [
                {
                  "url_title": "微博正文",
                  "short_url": "http://t.cn/AXTomb",
                  "ori_url": "sinaweibo://detail?mblogid=TombPost1",
                  "url_type": 0
                }
              ],
              "retweeted_status": $QUOTED_JSON
            }
            """.trimIndent()
        val dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.path == "/ajax/statuses/show?id=TombPost1") {
                        MockResponse().setBody("""{"ok":1,"data":$linkedTarget}""")
                    } else {
                        MockResponse().setBody("""{"ok":1,"data":[]}""")
                    }
            }
        runWithWorkspace("status-link-direct.db", dispatcher, { outer }) { _, _, openedDetail ->
            compose.onNodeWithText("微博正文 ↗").performClick()
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                openedDetail.value?.post?.id == "8910"
            }
            assertNull(
                "In-app status route must not launch browser",
                shadowOf(compose.activity).peekNextStartedActivity(),
            )
        }
    }

    @Test
    fun bareShortLinkRedirectingToWeiboStatusOpensNativeDetailWithoutBrowser() {
        val linkedTarget =
            """{"id":8920,"mblogid":"ShortTarget2","user":{"id":6011,"screen_name":"tombkeeper"},""" +
                """"text_raw":"短链跳转目标微博"}"""
        var shortLinkCookies: String? = "unset"
        val dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    when (request.path) {
                        "/t.cn/AXBare" -> {
                            shortLinkCookies = request.getHeader("Cookie")
                            MockResponse()
                                .setResponseCode(302)
                                .addHeader("Location", "https://m.weibo.cn/status/8920")
                        }
                        "/t.cn/AXExternal" ->
                            MockResponse()
                                .setResponseCode(302)
                                .addHeader("Location", "https://example.org/news")
                        "/ajax/statuses/show?id=8920" ->
                            MockResponse().setBody("""{"ok":1,"data":$linkedTarget}""")
                        else -> MockResponse().setBody("""{"ok":1,"data":[]}""")
                    }
            }
        runWithWorkspace("status-link-short.db", dispatcher, ::bareShortPostJson) { server, workspace, openedDetail ->
            val origin = server.url("/").toString().trimEnd('/')
            compose.onNodeWithText("微博正文 ↗").performClick()
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                openedDetail.value?.post?.id == "8920"
            }
            assertNull("Short-link redirect probe must stay cookie-less", shortLinkCookies)
            assertNull(
                "In-app status route must not launch browser",
                shadowOf(compose.activity).peekNextStartedActivity(),
            )
            assertOpensExternal(
                workspace,
                "$origin/t.cn/AXExternal",
                "https://${server.hostName}:${server.port}/t.cn/AXExternal",
            )
            val articleUrl = "https://weibo.com/ttarticle/p/show?id=230940123456"
            assertOpensExternal(workspace, articleUrl, articleUrl)
        }
    }

    private fun bareShortPostJson(origin: String): String =
        """
        {
          "id": 8903,
          "mblogid": "RepostB",
          "user": {"id": 6005, "screen_name": "魔法师蛋小丁"},
          "text_raw": "http://t.cn/AXBare",
          "url_struct": [
            {
              "url_title": "微博正文",
              "short_url": "http://t.cn/AXBare",
              "long_url": "$origin/t.cn/AXBare",
              "url_type": 0
            }
          ],
          "retweeted_status": $QUOTED_JSON
        }
        """.trimIndent()

    private fun assertOpensExternal(
        workspace: AppWorkspace,
        inputUrl: String,
        expectedData: String,
    ) {
        compose.runOnIdle { workspace.openContentLink(inputUrl) }
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(compose.activity).peekNextStartedActivity() != null
        }
        val intent = requireNotNull(shadowOf(compose.activity).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(expectedData, intent.dataString)
    }

    private fun runWithWorkspace(
        dbName: String,
        dispatcher: Dispatcher,
        outerJson: (String) -> String,
        block: (MockWebServer, AppWorkspace, MutableState<AppPage.Detail?>) -> Unit,
    ) {
        val app = RuntimeEnvironment.getApplication()
        MockWebServer().use { server ->
            server.dispatcher = dispatcher
            val origin = server.url("/").toString().trimEnd('/')
            val post: Status = requireNotNull(WeiboPayloads(origin).status(Json.parseToJsonElement(outerJson(origin))))
            val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
            val database = WeiboDatabase.open(app, dbName)
            val parent = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val source =
                AppSource(
                    api,
                    database,
                    WeiboRepository(api, database),
                    parent,
                    "loopback-isolated",
                )
            val openedDetail = mutableStateOf<AppPage.Detail?>(null)
            val workspace =
                AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), compose.activity) { page ->
                    if (page is AppPage.Detail) openedDetail.value = page
                }
            val item = runBlocking { post.toCardItem(emptyMap()) }
            try {
                compose.setContent {
                    MaterialTheme {
                        CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                            StatusCard(item, workspace.cardActions(post))
                        }
                    }
                }
                block(server, workspace, openedDetail)
            } finally {
                workspace.clear()
                val retirement = source.retire()
                compose.waitUntil(5_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    retirement.isCompleted
                }
                parent.cancel()
                database.close()
                app.deleteDatabase(dbName)
            }
        }
    }

    companion object {
        private const val QUOTED_JSON =
            """{"id":8902,"mblogid":"Quoted1","user":{"id":6003,"screen_name":"村民F_"},"text_raw":"原博引用内容"}"""
    }
}
