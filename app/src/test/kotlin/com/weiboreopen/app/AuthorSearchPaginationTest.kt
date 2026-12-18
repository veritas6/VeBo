package com.weiboreopen.app

import android.content.Intent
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
import androidx.compose.runtime.key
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import org.junit.After
import org.junit.Assert.assertEquals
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
import androidx.compose.foundation.layout.WindowInsets as ComposeWindowInsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AuthorSearchPaginationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var workspace: AppWorkspace
    private lateinit var model: WeiboAppViewModel
    private val author = mutableStateOf("6005")
    private val detail = mutableStateOf<AppPage.Detail?>(null)
    private var observedNavInset = 0
    private var navigationBarTop = 0f

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        compose.runOnIdle {
            val factory = ViewModelProvider.AndroidViewModelFactory(app)
            model = ViewModelProvider(compose.activity, factory)[WeiboAppViewModel::class.java]
            model.initialize(true, true, FixtureReadOptions(readFailure = "profile-search-2-held"))
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready) { "Isolation startup failed: ${model.state.value.message}" }
        workspace =
            AppWorkspace(requireNotNull(model.source.value), model, SnackbarHostState(), compose.activity) {
                detail.value = it as AppPage.Detail
            }
    }

    @After
    fun cleanup() {
        workspace.clear()
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
    }

    @Test
    fun retryAppendAndReturnToLastPostThenSearchOtherAuthor() {
        mountProfile()
        search("离线影像笔记")
        scrollTo("作者甲分页01")
        scrollTo("加载更多")
        verifyRetryGeometry()
        scrollTo("作者甲分页12")
        val last = compose.onNodeWithText("作者甲分页12", substring = true)
        val before = last.fetchSemanticsNode().boundsInRoot.top
        last.performClick()
        compose.waitUntil(5_000) { detail.value?.post?.id == "8812" }
        compose.runOnIdle { detail.value = null }
        awaitText("作者甲分页12")
        assertEquals(before, last.fetchSemanticsNode().boundsInRoot.top, 2f)
        scrollTo("作者甲分页01")
        compose.runOnIdle { author.value = "6003" }
        search("离线图像笔记")
        scrollTo("作者乙分页01")
        scrollTo("加载更多")
        compose.onNodeWithText("加载更多").performClick()
        scrollTo("作者乙分页12")
        compose.onNodeWithText("作者甲分页12", substring = true).assertDoesNotExist()
        assertEquals(
            listOf(
                "author_search_page=1 rejected=false",
                "author_search_page=2 rejected=true",
                "author_search_page=2 rejected=false",
                "author_search_page=1 rejected=false",
                "author_search_page=2 rejected=false",
            ),
            ShadowLog.getLogsForTag("WeiboFixture").map { it.msg }.filter { it.startsWith("author_search_page=") },
        )
    }

    @Test
    fun shareCurrentAuthorWithoutMovingSearchResults() {
        mountProfile()
        search("离线影像笔记")
        verifyAuthorShare("作者甲分页06", "https://weibo.com/u/6005")
        compose.runOnIdle { author.value = "6003" }
        search("离线图像笔记")
        verifyAuthorShare("作者乙分页06", "https://weibo.com/u/6003")
    }

    private fun verifyAuthorShare(
        body: String,
        expectedLink: String,
    ) {
        scrollTo(body)
        val row = compose.onNodeWithText(body, substring = true)
        val before = row.fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithContentDescription("作者更多").performClick()
        compose.onNodeWithText("分享用户").performClick()
        val chooser = requireNotNull(shadowOf(compose.activity).nextStartedActivity)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals(expectedLink, send.getStringExtra(Intent.EXTRA_TEXT))
        row.assertIsDisplayed()
        assertEquals(before, row.fetchSemanticsNode().boundsInRoot.top, 2f)
        compose.onNodeWithText("分享用户").assertDoesNotExist()
    }

    private fun mountProfile() {
        compose.runOnIdle { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    val inset = ComposeWindowInsets.navigationBars.getBottom(LocalDensity.current)
                    SideEffect { observedNavInset = inset }
                    Box(Modifier.fillMaxSize()) {
                        val covered = detail.value != null
                        Scaffold { padding ->
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .padding(padding)
                                    .consumeWindowInsets(padding)
                                    .then(if (covered) Modifier.clearAndSetSemantics {} else Modifier),
                            ) {
                                key(author.value) {
                                    AppContent(
                                        AppPage.Profile(author.value),
                                        HomeTab.Feed,
                                        M0State(false, true, ready = true),
                                        FeedRetap(),
                                        {},
                                        {},
                                        {},
                                    )
                                }
                            }
                        }
                        detail.value?.let { DetailPane(it, { detail.value = null }, active = true) }
                    }
                }
            }
        }
        dispatchNavigationInsets()
    }

    private fun verifyRetryGeometry() {
        val original = visibleAuthorBodies()
        check(original.size >= 2) { "Expected at least two visible author rows: $original" }
        compose.onNodeWithText("加载更多").performClick()
        awaitText("重试")
        val retry = compose.onNode(hasText("重试") and hasClickAction())
        retry.assertIsDisplayed()
        val button = retry.fetchSemanticsNode()
        val fullyVisible = button.boundsInRoot.height >= button.size.height - 2f
        val buttonWindowBottom = button.positionInWindow.y + button.size.height
        val aboveNavigationBar = buttonWindowBottom <= navigationBarTop
        val error = visibleAuthorBodies()
        retry.performClick()
        compose.waitUntil(5_000) {
            ShadowLog.getLogsForTag("WeiboFixture").any { it.msg == "author_search_retry_hold=started" }
        }
        val loading =
            try {
                compose.onNodeWithContentDescription("正在搜索主页").assertIsDisplayed()
                visibleAuthorBodies()
            } finally {
                releaseAuthorResponse()
            }
        compose.waitUntil(5_000) {
            val config = compose.onNode(hasScrollAction()).fetchSemanticsNode().config
            config.getOrNull(SemanticsProperties.IndexForKey)?.invoke("status:8812") == 13
        }
        val appended = visibleAuthorBodies()
        println("author_retry_geometry original=$original error=$error loading=$loading")
        println("author_retry_geometry appended=$appended fullyVisible=$fullyVisible")
        println("retry_window_bottom=$buttonWindowBottom navigation_top=$navigationBarTop")
        assertEquals("Retry button must be fully visible", true, fullyVisible)
        assertEquals("Retry touch bounds must end above the navigation bar", true, aboveNavigationBar)
        for ((name, y) in original) {
            assertEquals("error $name", y, error.getValue(name), 2f)
            assertEquals("loading $name", y, loading.getValue(name), 2f)
            assertEquals("appended $name", y, appended.getValue(name), 2f)
        }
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

    private fun visibleAuthorBodies(): Map<String, Float> =
        (1..10)
            .mapNotNull { index ->
                val name = "作者甲分页${index.toString().padStart(2, '0')}"
                val node = compose.onAllNodesWithText(name, substring = true).fetchSemanticsNodes().singleOrNull()
                node?.boundsInRoot?.takeIf { it.height >= node.size.height - 2f }?.let { name to it.top }
            }.toMap()

    private fun releaseAuthorResponse() {
        val url = URI.create("${model.fixtureOrigin}/fixture/author-search/release").toURL()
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

    private fun search(name: String) {
        awaitText(name)
        compose.onNodeWithContentDescription("搜索主页微博").performClick()
        compose.onNodeWithContentDescription("搜索微博").performTextInput("authorpagefixture")
        compose.onNodeWithText("搜索").performClick()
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
}
