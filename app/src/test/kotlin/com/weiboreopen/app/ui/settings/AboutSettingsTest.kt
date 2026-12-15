package com.weiboreopen.app.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.AppSource
import com.weiboreopen.app.AppWorkspace
import com.weiboreopen.app.LocalAppWorkspace
import com.weiboreopen.app.WeiboAppViewModel
import com.weiboreopen.app.openLoopbackDatabase
import com.weiboreopen.app.settingsExternalUrl
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AboutSettingsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var workspace: AppWorkspace
    private lateinit var parent: CoroutineScope

    @Before
    fun setupWorkspace() {
        val app = RuntimeEnvironment.getApplication()
        parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = openLoopbackDatabase(app, true)
        val api = WeiboAjaxClient("http://127.0.0.1:1", allowLoopback = true)
        val source = AppSource(api, database, WeiboRepository(api, database), parent, "loopback-isolated")
        workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
    }

    @After
    fun closeWorkspace() {
        runBlocking { workspace.source.retire().join() }
        workspace.source.database.close()
        parent.cancel()
    }

    @Test
    fun opensLocalNotesWithoutDispatchAndReturnsToScrolledAbout() {
        val actions = mutableListOf<SettingsAction>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    SettingsScreen(SettingsUiState(), { actions.add(it) }, Modifier.height(260.dp))
                }
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("关于与帮助"))
        compose.onNodeWithText("关于与帮助").performClick()
        compose.onNodeWithText("阅读帮助").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("本地测试与诊断").assertDoesNotExist()
        val entry = compose.onNodeWithText("使用说明与隐私")
        entry.performScrollTo().assertIsDisplayed()
        val bounds = entry.fetchSemanticsNode().boundsInRoot
        entry.performClick()

        assertLocalNotesAreReadable()
        compose.runOnIdle { assertTrue(actions.isEmpty()) }
        compose.onNodeWithText("微博服务使用协议").performScrollTo().performClick()
        compose.onNodeWithText("微博隐私政策").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(
                listOf("https://www.weibo.com/signup/v5/protocol", "https://privacy.weibo.com/policy"),
                actions.map(::settingsExternalUrl),
            )
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        entry.assertIsDisplayed()
        assertEquals(bounds, entry.fetchSemanticsNode().boundsInRoot)
        entry.performClick()
        compose.onNodeWithContentDescription("返回").performClick()
        assertEquals(bounds, entry.fetchSemanticsNode().boundsInRoot)
    }

    private fun assertLocalNotesAreReadable() {
        val copyAnchors =
            listOf(
                "账号会话加密保存在本应用的私有存储中",
                "草稿附件按账号在本机管理",
                "两项都保留草稿和附件",
                "也会清理未领取的待处理分享",
                "已存入相册的文件仍保留",
                "微博服务 · 官方资料",
            )
        for (anchor in copyAnchors) {
            compose.onNodeWithText(anchor, substring = true).performScrollTo().assertIsDisplayed()
        }
    }
}
