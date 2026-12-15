package com.weiboreopen.app

import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
class PostWebTargetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun repostMblogidAndOriginalBidOpenTheirOwnPages() =
        verifyTargets(
            ",\"bid\":\"OriginalB\"",
            "https://weibo.com/6003/OriginalB",
        )

    @Test
    fun originalWithoutShortIdentifierUsesNumericDetail() = verifyTargets("", "https://m.weibo.cn/detail/8902")

    private fun verifyTargets(
        originalIdentifier: String,
        expectedOriginal: String,
    ) {
        val original =
            """{"id":8902,"user":{"id":6003,"screen_name":"原作者"},"text_raw":"原帖正文"$originalIdentifier}"""
        val outer =
            """{"id":8901,"mblogid":"RepostA","user":{"id":6005,"screen_name":"转发者"},""" +
                """"text_raw":"转发正文","retweeted_status":$original}"""
        val post = runBlocking { WeiboPayloads().status(Json.parseToJsonElement(outer)) }
        val app = RuntimeEnvironment.getApplication()
        MockWebServer().use { server ->
            server.dispatcher =
                object : okhttp3.mockwebserver.Dispatcher() {
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                        val body =
                            if (request.path.orEmpty().contains("statuses/show")) {
                                """{"ok":1,"data":$original}"""
                            } else {
                                """{"ok":1,"data":[]}"""
                            }
                        return MockResponse().setBody(body)
                    }
                }
            val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
            val database = WeiboDatabase.open(app, "post-web-target.db")
            val source =
                AppSource(
                    api,
                    database,
                    WeiboRepository(api, database),
                    CoroutineScope(SupervisorJob() + Dispatchers.Default),
                    "loopback-isolated",
                )
            try {
                exercise(source, requireNotNull(post), expectedOriginal)
            } finally {
                runBlocking { source.retire().join() }
                database.close()
                app.deleteDatabase("post-web-target.db")
            }
        }
    }

    private fun exercise(
        source: AppSource,
        post: Status,
        expectedOriginal: String,
    ) {
        val detail = mutableStateOf<AppPage.Detail?>(null)
        val model = WeiboAppViewModel(RuntimeEnvironment.getApplication())
        val workspace =
            AppWorkspace(
                source,
                model,
                SnackbarHostState(),
                compose.activity,
            ) {
                detail.value = it as AppPage.Detail
            }
        val item = runBlocking { post.toCardItem(emptyMap()) }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    val page = detail.value
                    if (page == null) {
                        StatusCard(item, workspace.cardActions(post))
                    } else {
                        DetailPane(page, { detail.value = null }, true)
                    }
                    AppOverlays()
                }
            }
        }
        if (expectedOriginal.contains("OriginalB")) {
            verifyShareSheet(
                expectedTitle = "@转发者",
                expectedBody = "@转发者：转发正文",
                expectedLink = "https://weibo.com/6005/RepostA",
            )
            model.setAppearance(Appearance.Light)
            openLink(workspace, "https://weibo.com/6005/RepostA", CustomTabsIntent.COLOR_SCHEME_LIGHT)
        }
        compose.onNode(hasText("原帖正文") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { detail.value?.post?.id == "8902" }
        verifyShareSheet(
            expectedTitle = "@原作者",
            expectedBody = "@原作者：原帖正文",
            expectedLink = expectedOriginal,
        )
        val detailBeforeLaunch = requireNotNull(detail.value)
        model.setAppearance(Appearance.Dark)
        openLink(workspace, expectedOriginal, CustomTabsIntent.COLOR_SCHEME_DARK)
        model.setAppearance(Appearance.System)
        openLink(workspace, expectedOriginal, CustomTabsIntent.COLOR_SCHEME_SYSTEM)
        model.setAppearance(Appearance.Dark)
        model.updateReaderPreferences { it.copy(useCustomTabs = false) }
        openLink(workspace, expectedOriginal, null)
        assertSame(detailBeforeLaunch, detail.value)
        workspace.clear()
    }

    private fun openShareSheet() {
        compose.onNodeWithContentDescription("更多").performClick()
        val share = hasText("分享") and hasClickAction()
        compose.waitUntil(5_000) { compose.onAllNodes(share).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("打开网页", useUnmergedTree = true).assertDoesNotExist()
        compose.onNode(share).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("分享微博"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun verifyShareSheet(
        expectedTitle: String,
        expectedBody: String,
        expectedLink: String,
    ) {
        openShareSheet()
        compose.onNodeWithText(expectedLink, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("复制链接", useUnmergedTree = true).performClick()
        val clipboard = requireNotNull(compose.activity.getSystemService(ClipboardManager::class.java))
        compose.waitUntil(5_000) {
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString() == expectedLink
        }
        openShareSheet()
        compose.onNodeWithText("系统分享", useUnmergedTree = true).performClick()
        val activity = shadowOf(compose.activity)
        compose.waitUntil(5_000) { activity.peekNextStartedActivity() != null }
        val chooser = requireNotNull(activity.nextStartedActivity)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)
        assertTrue(excluded?.contains(ComponentName(compose.activity, MainActivity::class.java)) == true)
        val send = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals(expectedTitle, send.getStringExtra(Intent.EXTRA_TITLE))
        assertEquals("$expectedBody\n$expectedLink", send.getStringExtra(Intent.EXTRA_TEXT))
    }

    private fun openLink(
        workspace: AppWorkspace,
        expected: String,
        colorScheme: Int?,
    ) {
        compose.runOnIdle { workspace.openLink(expected) }
        val intent = requireNotNull(shadowOf(compose.activity).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(expected, intent.dataString)
        if (colorScheme == null) {
            assertFalse(intent.hasExtra(CustomTabsIntent.EXTRA_SESSION))
            assertFalse(intent.hasExtra(CustomTabsIntent.EXTRA_COLOR_SCHEME))
        } else {
            assertTrue(intent.hasExtra(CustomTabsIntent.EXTRA_SESSION))
            assertEquals(colorScheme, intent.getIntExtra(CustomTabsIntent.EXTRA_COLOR_SCHEME, -1))
        }
    }
}
