package com.weiboreopen.app

import android.graphics.Insets
import android.os.Looper
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.WriteAction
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import androidx.compose.foundation.layout.WindowInsets as ComposeWindowInsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FavoritePageRetryTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var workspace: AppWorkspace
    private lateinit var model: WeiboAppViewModel
    private val detail = mutableStateOf<AppPage.Detail?>(null)
    private var observedNavInset = 0
    private var navigationBarTop = 0f

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        val trial = UUID.randomUUID().toString().replace("-", "")
        compose.runOnIdle {
            val factory = ViewModelProvider.AndroidViewModelFactory(app)
            model = ViewModelProvider(compose.activity, factory)[WeiboAppViewModel::class.java]
            model.initialize(true, true, FixtureReadOptions(readFailure = "favorites-2-held", storageId = trial))
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready) { "NOT_MEASURED: isolation startup failed" }
        val source = requireNotNull(model.source.value)
        check(source.accountScope == "loopback-isolated-$trial")
        workspace =
            AppWorkspace(source, model, SnackbarHostState(), compose.activity) {
                detail.value = it as AppPage.Detail
            }
        // Existing fixture posts only. 1004 is already a member. Order short text rows at the first-page tail.
        runBlocking {
            for (id in FAVORITES.drop(1)) {
                val result = source.api.write(id, WriteAction.Favorite, true)
                check(result is ApiResult.Success) { "NOT_MEASURED: seed $id" }
            }
        }
    }

    @After
    fun cleanup() {
        if (::workspace.isInitialized) workspace.clear()
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
    }

    @Test
    fun swipeSavedTabsAndReturnToScrolledFavorites() {
        mountFavorites()
        scrollTo("加载更多")
        val original = bodies()
        assertTrue(original.isNotEmpty())
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.onNodeWithText("搜索已加载的点赞").assertIsDisplayed()
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.onNodeWithText("搜索评论").assertIsDisplayed()
        compose.onRoot().performTouchInput { swipeRight() }
        compose.onNodeWithText("搜索已加载的点赞").assertIsDisplayed()
        compose.onNodeWithText("收藏").performClick()
        compose.onNodeWithText("搜索已加载的收藏").assertIsDisplayed()
        assertEquals(original, bodies())
        assertEquals(1, events().count { it.startsWith("favorites_page=1 ") })
    }

    @Test
    fun retrySecondPageWithoutMovingVisibleFavorites() {
        mountFavorites()
        scrollTo("加载更多")
        awaitIds(FAVORITES.take(10))
        val original = bodies()
        check(original.size >= 2) { "NOT_MEASURED: expected two complete first-page bodies, got $original" }
        println("favorite_retry_original=$original")
        compose.onNodeWithText("加载更多").performClick()
        awaitText("重试")
        val retry = compose.onNode(hasText("重试") and hasClickAction())
        retry.assertIsDisplayed()
        val button = retry.fetchSemanticsNode()
        val fullyVisible = button.boundsInRoot.height >= button.size.height - 2f
        val buttonBottom = button.positionInWindow.y + button.size.height
        val rejected = bodies()
        val errorIds = visibleKeys(FAVORITES)
        println("favorite_retry_error=$rejected ids=$errorIds buttonBottom=$buttonBottom navTop=$navigationBarTop")
        retry.performClick()
        val held =
            try {
                compose.waitUntil(5_000) { events().contains("favorites_retry_hold=started") }
                compose.onNodeWithContentDescription("正在加载").assertExists()
                bodies() to visibleKeys(FAVORITES)
            } finally {
                releaseResponse()
            }
        awaitIds(FAVORITES)
        val appended = bodies()
        val finalIds = visibleKeys(FAVORITES)
        println("favorite_retry_geometry original=$original rejected=$rejected held=${held.first} appended=$appended")
        println("favorite_retry_ids error=$errorIds held=${held.second} final=$finalIds")
        println("favorite_retry_button fullyVisible=$fullyVisible bottom=$buttonBottom navigationTop=$navigationBarTop")
        verifyLastPostReturn()
        assertEquals(
            listOf(
                "favorites_page=1 rejected=false",
                "favorites_page=2 rejected=true",
                "favorites_page=2 rejected=false",
            ),
            events().filter { it.startsWith("favorites_page=") },
        )
        assertEquals(FAVORITES.take(10), errorIds)
        assertEquals(errorIds, held.second)
        assertEquals(FAVORITES, finalIds)
        assertTrue("retry button must be fully visible", fullyVisible)
        assertTrue("retry button must end above navigation bar", buttonBottom <= navigationBarTop)
        for ((name, y) in original) {
            assertEquals("error $name", y, rejected[name] ?: Float.NaN, 2f)
            assertEquals("held $name", y, held.first[name] ?: Float.NaN, 2f)
            assertEquals("appended $name", y, appended[name] ?: Float.NaN, 2f)
        }
    }

    private fun mountFavorites() {
        compose.runOnIdle { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    val inset = ComposeWindowInsets.navigationBars.getBottom(LocalDensity.current)
                    SideEffect { observedNavInset = inset }
                    Box(Modifier.fillMaxSize()) {
                        Scaffold { padding ->
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .padding(padding)
                                    .consumeWindowInsets(padding)
                                    .then(if (detail.value != null) Modifier.clearAndSetSemantics {} else Modifier),
                            ) {
                                MyInteractionsPane(back = {}, online = false, canFetch = true)
                            }
                        }
                        detail.value?.let { DetailPane(it, { detail.value = null }, active = true) }
                    }
                }
            }
        }
        dispatchNavigationInsets()
    }

    private fun dispatchNavigationInsets() {
        val navigationInset = 72
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            val location = IntArray(2)
            decor.getLocationInWindow(location)
            navigationBarTop = (location[1] + decor.height - navigationInset).toFloat()
            decor.dispatchApplyWindowInsets(
                WindowInsets
                    .Builder()
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, navigationInset))
                    .setVisible(WindowInsets.Type.navigationBars(), true)
                    .build(),
            )
        }
        compose.waitUntil(5_000) { observedNavInset == navigationInset }
        check(navigationBarTop > 0f)
    }

    private fun verifyLastPostReturn() {
        val text = "这个边界之前还有一页微博。"
        scrollTo(text)
        val row = compose.onNodeWithText(text, substring = true)
        val before = row.fetchSemanticsNode().boundsInRoot.top
        row.performClick()
        compose.waitUntil(5_000) { detail.value?.post?.id == FAVORITES.last() }
        awaitText("微博正文")
        compose.onNodeWithContentDescription("返回").performClick()
        awaitText(text)
        row.assertIsDisplayed()
        val returned = row.fetchSemanticsNode().boundsInRoot.top
        println("favorite_last_post_return before=$before returned=$returned")
        assertEquals(before, returned, 2f)
    }

    private fun visibleKeys(ids: List<String>): List<String> {
        val config = compose.onNode(hasScrollAction()).fetchSemanticsNode().config
        val indexForKey = requireNotNull(config.getOrNull(SemanticsProperties.IndexForKey))
        return ids.filter { indexForKey(it) >= 0 }.sortedBy(indexForKey)
    }

    private fun awaitIds(ids: List<String>) {
        compose.waitUntil(5_000) { visibleKeys(FAVORITES) == ids }
    }

    private fun bodies(): Map<String, Float> =
        FIRST_PAGE_BODIES
            .mapNotNull { name ->
                val node = compose.onAllNodesWithText(name, substring = true).fetchSemanticsNodes().singleOrNull()
                node?.boundsInRoot?.takeIf { it.height >= node.size.height - 2f }?.let { name to it.top }
            }.toMap()

    private fun releaseResponse() {
        val url = URI.create("${model.fixtureOrigin}/fixture/favorites/release").toURL()
        val request = url.openConnection() as HttpURLConnection
        try {
            request.requestMethod = "POST"
            request.connectTimeout = 2_000
            request.readTimeout = 2_000
            assertEquals(200, request.responseCode)
        } finally {
            request.disconnect()
        }
    }

    private fun scrollTo(text: String) {
        compose.waitUntil(5_000) {
            runCatching {
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(text, substring = true))
            }.isSuccess
        }
        awaitText(text)
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun events(): List<String> = ShadowLog.getLogsForTag("WeiboFixture").map { it.msg }

    private companion object {
        val FAVORITES =
            listOf("1004", "1005", "1003", "998", "995", "1002", "1001", "997", "994", "1016", "1000", "1015", "1014")
        val FIRST_PAGE_BODIES =
            listOf(
                "早上好",
                "第一页到这里结束，下一页从更早的样本开始。",
                "这条转发引用了已删除的微博。",
                "离线时间线到这里结束。",
                "第一次离线后的新微博。",
            )
    }
}
