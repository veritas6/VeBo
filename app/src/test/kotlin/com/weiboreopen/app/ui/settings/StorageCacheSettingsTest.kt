package com.weiboreopen.app.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.weiboreopen.app.AppSource
import com.weiboreopen.app.AppWorkspace
import com.weiboreopen.app.LocalAppWorkspace
import com.weiboreopen.app.WeiboAppViewModel
import com.weiboreopen.app.openLoopbackDatabase
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
class StorageCacheSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun cacheControlsLiveInsideMediaStorageSubpageWithSizeBreakdownAndTwoTiers() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = openLoopbackDatabase(app, isolated = true)
        val api = WeiboAjaxClient("http://127.0.0.1:1/", allowLoopback = true)
        val source = AppSource(api, database, WeiboRepository(api, database), scope, "storage-settings-test")
        val workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
        val actions = mutableListOf<SettingsAction>()
        val stats =
            CacheStorageStats(
                imageBytes = 12L * 1_024L * 1_024L,
                offlineBytes = 2L * 1_024L * 1_024L,
                measured = true,
            )
        try {
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                        SettingsScreen(
                            state = SettingsUiState(storageStats = stats),
                            onAction = actions::add,
                        )
                    }
                }
            }
            compose.onNodeWithText("清理图片缓存").assertDoesNotExist()
            compose.onNodeWithText("图片与离线缓存").assertDoesNotExist()
            compose.onNodeWithText("媒体与保存").performClick()
            val storage = hasText("存储与缓存") and hasClickAction()
            compose
                .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                .performScrollToNode(storage)
            compose.onNodeWithText("14.0 MB").assertExists()
            compose.onNode(storage).performClick()
            compose.onNodeWithText("空间占用").assertExists()
            compose.onNodeWithText("12.0 MB").assertExists()
            compose.onNodeWithText("2.0 MB").assertExists()
            compose.onNodeWithText("仅清理图片缓存").performClick()
            compose.onNodeWithText("仅清理图片缓存？").assertExists()
            compose.onNodeWithText("保留离线内容、阅读位置、草稿及相册图片", substring = true).assertExists()
            compose.onNodeWithText("确认清理").performClick()
            compose.onNodeWithText("清理全部缓存").performClick()
            compose.onNodeWithText("清理全部缓存？").assertExists()
            compose.onNodeWithText("离线列表、消息缓存和阅读位置", substring = true).assertExists()
            compose.onNodeWithText("确认清理").performClick()
            assertEquals(listOf(SettingsAction.ClearImageCache, SettingsAction.ClearCache), actions)
        } finally {
            runBlocking { source.retire().join() }
            database.close()
            scope.cancel()
        }
    }

    @Test
    fun formatStorageBytesHandlesBoundariesCleanly() {
        assertEquals("0 B", formatStorageBytes(-10L))
        assertEquals("512 B", formatStorageBytes(512L))
        assertEquals("4 KB", formatStorageBytes(4L * 1_024L))
        assertEquals("1.5 MB", formatStorageBytes(1_572_864L))
        assertEquals("2.25 GB", formatStorageBytes(2_415_919_104L))
    }
}
