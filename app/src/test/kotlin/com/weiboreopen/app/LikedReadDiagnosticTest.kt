package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LikedReadDiagnosticTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun likedListDistinguishesIdentityAndPageFailuresWithoutChangingRequests() {
        MockWebServer().use { server ->
            val app = RuntimeEnvironment.getApplication()
            val model = WeiboAppViewModel(app)
            val database = openLoopbackDatabase(app, true)
            val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
            val source = AppSource(api, database, WeiboRepository(api, database), CoroutineScope(Dispatchers.Default))
            val workspace = AppWorkspace(source, model, SnackbarHostState(), compose.activity) {}
            try {
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"favorites":[]}}"""))
                mount(workspace)
                try {
                    awaitText("还没有收藏的微博。")
                } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
                    throw AssertionError("requests=${server.requestCount} ${compose.onRoot().printToString()}", failure)
                }
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"uid":"fixture-name"}}"""))
                compose.onNodeWithText("赞过").performClick()
                awaitText("暂时无法读取点赞记录")
                assertEquals(2, server.requestCount)

                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"uid":6005}}"""))
                server.enqueue(MockResponse().setResponseCode(404).setBody("fixture response must stay private"))
                compose.onNodeWithText("重试").performClick()
                compose.waitUntil(5_000) {
                    flushUiUpdates()
                    server.requestCount >= 4 && compose.onAllNodesWithText("重试").fetchSemanticsNodes().isNotEmpty()
                }
                awaitText("暂时无法读取点赞记录")
                assertEquals(4, server.requestCount)
                assertEquals(
                    listOf(
                        "/ajax/favorites/all_fav",
                        "/ajax/config/get",
                        "/ajax/config/get",
                        "/ajax/statuses/likelist",
                    ),
                    List(4) { server.takeRequest(1, TimeUnit.SECONDS)?.requestUrl?.encodedPath },
                )
                assertEquals(
                    listOf(
                        "liked_read phase=identity stage=Schema status=200",
                        "liked_read phase=page stage=Http status=404",
                    ),
                    ShadowLog.getLogsForTag("WeiboRead").map { it.msg }.filter { it.startsWith("liked_read ") },
                )
            } finally {
                workspace.clear()
                runBlocking { source.retire().join() }
                database.close()
            }
        }
    }

    private fun mount(workspace: AppWorkspace) {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    MyInteractionsPane(back = {}, online = true, canFetch = true)
                }
            }
        }
    }

    private fun flushUiUpdates() {
        // Publish state from loopback callbacks before the pager's next composition.
        shadowOf(Looper.getMainLooper()).idle()
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun awaitText(label: String) {
        compose.waitUntil(5_000) {
            flushUiUpdates()
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
