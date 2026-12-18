package com.weiboreopen.app.media

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.media3.common.Player
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import com.weiboreopen.core.LoopbackFixtureServer
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.SingleExoPlayerManager
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.weiboImageLoader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LivePhotoViewerTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun livePageStartsWithoutSecondTapAndRestoresStaticPageOnSwipe() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val origin = server.url("/").toString().trimEnd('/')
            val app = RuntimeEnvironment.getApplication()
            val first = "$origin/media/live-motion.mp4"
            val second = "$origin/media/live-motion-2.mp4"
            val pictures = fixturePictures(origin)
            val manager = SingleExoPlayerManager(app, origin) { "test" }
            val visible = mutableStateOf(true)
            try {
                compose.setContent {
                    MaterialTheme {
                        if (visible.value) {
                            FullScreenImageViewer(
                                pictures,
                                0,
                                manager,
                                ImageViewerActions({ visible.value = false }, {}, {}),
                            )
                        }
                    }
                }
                compose.runOnIdle {
                    val uri =
                        manager.player.currentMediaItem
                            ?.localConfiguration
                            ?.uri
                    assertEquals(first, uri.toString())
                    assertEquals(Player.REPEAT_MODE_OFF, manager.player.repeatMode)
                }
                compose.onRoot().performTouchInput { swipeLeft() }
                compose.runOnIdle { assertFalse(manager.hasActiveMedia) }
                compose.onRoot().performTouchInput { swipeLeft() }
                compose.runOnIdle {
                    val uri =
                        manager.player.currentMediaItem
                            ?.localConfiguration
                            ?.uri
                    assertEquals(second, uri.toString())
                    visible.value = false
                }
                compose.runOnIdle { assertFalse(manager.hasActiveMedia) }
            } finally {
                compose.runOnIdle { manager.release() }
            }
        }
    }

    @Test
    fun holdingImageLoopsAndReleasePreservesTapAndSwipeGestures() {
        val app = RuntimeEnvironment.getApplication()
        LoopbackFixtureServer(app.assets).use { server ->
            val manager = SingleExoPlayerManager(app, server.origin) { "test" }
            try {
                showViewer(server.origin, manager)
                verifySuccessfulHold(compose.onRoot(), manager, server.origin)
                verifySuccessfulHold(compose.onNodeWithText("LIVE"), manager, server.origin)
                compose.onRoot().performTouchInput { click(center) }
                compose.mainClock.advanceTimeBy(400)
                compose.onNodeWithContentDescription("关闭").assertDoesNotExist()
                compose.onRoot().performTouchInput { click(center) }
                compose.mainClock.advanceTimeBy(400)
                compose.onNodeWithContentDescription("关闭").assertExists()
                compose.onRoot().performTouchInput { doubleClick(center) }
                compose.onNodeWithContentDescription("关闭").assertExists()
                compose.onRoot().performTouchInput { doubleClick(center) }
                compose.onRoot().performTouchInput { swipeLeft() }
                compose.onNodeWithText("2 / 3").assertExists()
                compose.runOnIdle { assertFalse(manager.hasActiveMedia) }
                holdDown(compose.onRoot())
                liftPointer()
                compose.runOnIdle { assertFalse(manager.hasActiveMedia) }
            } finally {
                compose.runOnIdle { manager.release() }
            }
        }
    }

    @Test
    fun oldImageHoldCannotStopReplacementPlayback() {
        val app = RuntimeEnvironment.getApplication()
        LoopbackFixtureServer(app.assets).use { server ->
            val manager = SingleExoPlayerManager(app, server.origin) { "test" }
            try {
                showViewer(server.origin, manager)
                holdDown(compose.onRoot())
                val replacement =
                    try {
                        val matcher = hasClickAction() and hasAnyDescendant(hasText("LIVE"))
                        val control = compose.onNode(matcher, useUnmergedTree = true)
                        val action = control.fetchSemanticsNode().config[SemanticsActions.OnClick]
                        val toggle = requireNotNull(action.action)
                        compose.runOnIdle {
                            assertTrue(toggle())
                            assertTrue(toggle())
                        }
                        compose.runOnIdle {
                            assertTrue(manager.hasActiveMedia)
                            assertEquals(Player.REPEAT_MODE_OFF, manager.player.repeatMode)
                            manager.playbackSessionId
                        }
                    } finally {
                        liftPointer()
                    }
                compose.runOnIdle {
                    assertEquals(replacement, manager.playbackSessionId)
                    assertTrue(manager.hasActiveMedia)
                    assertEquals(Player.REPEAT_MODE_OFF, manager.player.repeatMode)
                }
            } finally {
                compose.runOnIdle { manager.release() }
            }
        }
    }

    private fun verifySuccessfulHold(
        target: SemanticsNodeInteraction,
        manager: SingleExoPlayerManager,
        origin: String,
    ) {
        val previousSession = compose.runOnIdle { manager.playbackSessionId }
        holdDown(target)
        try {
            compose.runOnIdle {
                assertEquals(previousSession + 1, manager.playbackSessionId)
                assertEquals(Player.REPEAT_MODE_ONE, manager.player.repeatMode)
                assertEquals(
                    "$origin/media/live-motion.mp4",
                    manager.player.currentMediaItem
                        ?.localConfiguration
                        ?.uri
                        .toString(),
                )
            }
        } finally {
            liftPointer()
        }
        compose.runOnIdle { assertFalse(manager.hasActiveMedia) }
        compose.onNodeWithText("LIVE").assertExists()
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun forbiddenLiveKeepsStillImageAndDoesNotReplayWhenReturningToPage() = verifyDeniedLive(403)

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun unauthorizedLiveKeepsStillImageAndDoesNotReplayWhenReturningToPage() = verifyDeniedLive(401)

    @OptIn(DelicateCoilApi::class)
    @Test
    fun signedRedirectFailureDefersDenialWhileRefreshingAndRetriesOnlyOnce() {
        MockWebServer().use { server ->
            val app = RuntimeEnvironment.getApplication()
            val cover = app.assets.open("sanitized/media/live-cover-1.jpg").use { it.readBytes() }
            server.dispatcher = signedFailureDispatcher(cover)
            server.start()
            val origin = "http://127.0.0.1:${server.port}"
            val manager = SingleExoPlayerManager(app, origin) { "test" }
            val loader = weiboImageLoader(app, origin) { "test" }
            val replacement = CompletableDeferred<String>()
            val refreshes = mutableListOf<Int>()
            val denial = "动态图暂不可播"
            SingletonImageLoader.setUnsafe(loader)
            try {
                val pictures = fixturePictures(origin).take(1)
                compose.setContent {
                    MaterialTheme {
                        FullScreenImageViewer(
                            pictures,
                            0,
                            manager,
                            ImageViewerActions({}, {}, {}),
                            onRefreshLivePhoto = { index ->
                                refreshes += index
                                replacement.await()
                            },
                        )
                    }
                }
                compose.waitUntil(10_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    manager.evidence.value.recovering
                }
                val session =
                    compose.runOnIdle {
                        assertEquals(listOf(0), refreshes)
                        assertTrue(manager.hasActiveMedia)
                        assertFalse(manager.evidence.value.videoOutputReady)
                        manager.playbackSessionId
                    }
                compose.onNodeWithContentDescription("全屏图片").assertIsDisplayed()
                compose.onNodeWithText(denial).assertDoesNotExist()
                replacement.complete("$origin/fresh.mp4?Expires=2")
                awaitLiveError(denial)
                compose.runOnIdle {
                    assertEquals(session, manager.playbackSessionId)
                    assertEquals(listOf(0), refreshes)
                    assertFalse(manager.hasActiveMedia)
                }
            } finally {
                replacement.cancel()
                compose.runOnIdle { manager.release() }
                loader.shutdown()
                SingletonImageLoader.reset()
            }
        }
    }

    private fun signedFailureDispatcher(cover: ByteArray): Dispatcher =
        object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                when (request.path) {
                    "/media/live-motion.mp4" ->
                        MockResponse().setResponseCode(302).setHeader("Location", "/signed.mp4?Expires=1")
                    "/signed.mp4?Expires=1", "/fresh.mp4?Expires=2" -> MockResponse().setResponseCode(403)
                    "/media/live-cover-1.jpg" ->
                        MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(cover))
                    else -> MockResponse().setResponseCode(404)
                }
        }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun requestTooLongLiveKeepsStillImageAndDoesNotReplayWhenReturningToPage() = verifyDeniedLive(414)

    @OptIn(DelicateCoilApi::class)
    private fun verifyDeniedLive(status: Int) {
        MockWebServer().use { server ->
            val app = RuntimeEnvironment.getApplication()
            val cover = app.assets.open("sanitized/media/live-cover-1.jpg").use { it.readBytes() }
            val mediaRequests = AtomicInteger()
            val detailRequests = AtomicInteger()
            val loginRequests = AtomicInteger()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        when (request.path) {
                            "/media/live-motion.mp4" -> {
                                mediaRequests.incrementAndGet()
                                MockResponse().setResponseCode(status)
                            }

                            "/ajax/statuses/show?id=986" -> {
                                detailRequests.incrementAndGet()
                                MockResponse().setBody("{}")
                            }

                            "/media/live-cover-1.jpg" ->
                                MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(cover))
                            else -> MockResponse().setResponseCode(404)
                        }
                }
            server.start()
            val origin = "http://127.0.0.1:${server.port}"
            val manager = SingleExoPlayerManager(app, origin) { "test" }
            val loader = weiboImageLoader(app, origin) { "test" }
            val verification = status == 401
            val message = if (verification) "动态图需验证 · 前往验证" else "动态图暂不可播"
            SingletonImageLoader.setUnsafe(loader)
            try {
                showViewer(origin, manager) { loginRequests.incrementAndGet() }
                assertDeniedLiveBehavior(status, message, manager, mediaRequests, detailRequests, loginRequests)
            } finally {
                compose.runOnIdle { manager.release() }
                loader.shutdown()
                SingletonImageLoader.reset()
            }
        }
    }

    private fun assertDeniedLiveBehavior(
        status: Int,
        message: String,
        manager: SingleExoPlayerManager,
        mediaRequests: AtomicInteger,
        detailRequests: AtomicInteger,
        loginRequests: AtomicInteger,
    ) {
        val verification = status == 401
        compose.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(message).fetchSemanticsNodes().size == 1 ||
                compose.onAllNodesWithText("LIVE 重试").fetchSemanticsNodes().size == 1
        }
        assertRenderedCover()
        assertEquals("HTTP $status must terminate the first Media3 load", 1, mediaRequests.get())
        assertEquals(0, detailRequests.get())
        compose.onNodeWithText(message).assertExists()
        compose.onNodeWithText("LIVE 重试").assertDoesNotExist()
        compose.onNodeWithText("前往官方登录").assertDoesNotExist()
        if (!verification) {
            compose.onNodeWithText("动态图需验证 · 前往验证").assertDoesNotExist()
            compose.mainClock.advanceTimeBy(3_500L)
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(message).fetchSemanticsNodes().isEmpty()
            }
        }
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.onNodeWithText("2 / 3").assertExists()
        compose.onRoot().performTouchInput { swipeRight() }
        compose.onNodeWithText("1 / 3").assertExists()
        assertRenderedCover()
        if (verification) {
            compose.onNodeWithText(message).assertExists()
        } else {
            compose.onNodeWithText(message).assertDoesNotExist()
        }
        holdDown(compose.onRoot())
        liftPointer()
        compose.runOnIdle { assertFalse(manager.hasActiveMedia) }
        assertEquals(1, mediaRequests.get())
        assertEquals(0, loginRequests.get())
        if (verification) {
            compose.onNodeWithText(message).performClick()
            assertEquals(1, loginRequests.get())
        }
        assertEquals(1, mediaRequests.get())
        assertEquals(0, detailRequests.get())
    }

    private fun assertRenderedCover() {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.runOnIdle { viewCenterMatches(compose.activity.window.decorView, Color(65, 125, 65)) }
        }
        compose.onNodeWithText("图片暂时无法加载").assertDoesNotExist()
    }

    @Test
    fun imageHoldFailureRemainsRetryableAfterRelease() = verifyFailedHold(onImage = true)

    @Test
    fun controlHoldFailureRemainsRetryableAfterRelease() = verifyFailedHold(onImage = false)

    private fun verifyFailedHold(onImage: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        LoopbackFixtureServer(app.assets).use { server ->
            server.failOnce("live-held")
            val manager = SingleExoPlayerManager(app, server.origin) { "test" }
            try {
                showViewer(server.origin, manager)
                awaitLiveError()
                val oldSession = compose.runOnIdle { manager.playbackSessionId }
                holdDown(if (onImage) compose.onRoot() else compose.onNodeWithText("LIVE 重试"))
                val rejectionCount: Int
                val failedSession: Long
                try {
                    compose.runOnIdle {
                        assertTrue(manager.playbackSessionId > oldSession)
                        assertEquals(Player.REPEAT_MODE_ONE, manager.player.repeatMode)
                    }
                    awaitLiveError()
                    failedSession = compose.runOnIdle { manager.playbackSessionId }
                    rejectionCount = liveStreamEvents().size
                    assertTrue(rejectionCount > 0)
                } finally {
                    liftPointer()
                }
                compose.onNodeWithText("LIVE 重试").assertExists()
                compose.runOnIdle {
                    assertFalse(manager.hasActiveMedia)
                    assertEquals(failedSession, manager.playbackSessionId)
                }
                assertEquals(rejectionCount, liveStreamEvents().size)
                releaseLiveFault(server.origin)
                compose.runOnIdle {
                    assertFalse(manager.hasActiveMedia)
                    assertEquals(failedSession, manager.playbackSessionId)
                }
                assertEquals(rejectionCount, liveStreamEvents().size)
                compose.onNodeWithText("LIVE 重试").performTouchInput { click(center) }
                compose.runOnIdle { assertEquals(failedSession + 1, manager.playbackSessionId) }
                compose.waitUntil(15_000) {
                    liveStreamEvents().drop(rejectionCount).any { it == "live_first_stream=accepted" }
                }
                compose.onNodeWithText("LIVE 重试").assertDoesNotExist()
            } finally {
                compose.runOnIdle { manager.release() }
            }
        }
    }

    private fun showViewer(
        origin: String,
        manager: SingleExoPlayerManager,
        onOfficialLogin: (() -> Unit)? = null,
    ) {
        val pictures = fixturePictures(origin)
        compose.setContent {
            MaterialTheme {
                val actions = ImageViewerActions({}, {}, {}, onOfficialLogin = onOfficialLogin)
                FullScreenImageViewer(pictures, 0, manager, actions)
            }
        }
        compose.onNodeWithText("1 / 3").assertExists()
    }

    private fun holdDown(target: SemanticsNodeInteraction) {
        target.performTouchInput {
            down(center)
            advanceEventTime(650)
            moveTo(center + Offset(1f, 0f))
        }
        compose.mainClock.advanceTimeBy(700)
        compose.waitForIdle()
    }

    private fun liftPointer() {
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
    }

    private fun awaitLiveError(message: String = "LIVE 重试") {
        compose.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(message).fetchSemanticsNodes().size == 1
        }
    }

    private fun liveStreamEvents() =
        ShadowLog.getLogsForTag("WeiboFixture").map { it.msg }.filter { it.startsWith("live_first_stream=") }

    private fun releaseLiveFault(origin: String) {
        val request =
            Request
                .Builder()
                .url("$origin/fixture/live/release")
                .post(ByteArray(0).toRequestBody())
                .build()
        OkHttpClient().newCall(request).execute().use { assertEquals(200, it.code) }
    }

    private fun fixturePictures(origin: String): List<PostMedia.Picture> {
        val app = RuntimeEnvironment.getApplication()
        val fixture =
            app.assets
                .open("sanitized/visual.json")
                .bufferedReader()
                .use { it.readText() }
        val pictures =
            WeiboPayloads(origin)
                .feed(Json.parseToJsonElement(fixture))
                .posts
                .single { it.id == "986" }
                .media
                .filterIsInstance<PostMedia.Picture>()
        assertEquals(
            listOf("$origin/media/live-motion.mp4", null, "$origin/media/live-motion-2.mp4"),
            pictures.map { it.livePhoto },
        )
        assertEquals(
            listOf(
                "$origin/media/live-cover-1.jpg",
                "$origin/media/live-cover.jpg?live=still",
                "$origin/media/live-cover-2.jpg",
            ),
            pictures.map { it.url },
        )
        return pictures
    }
}
