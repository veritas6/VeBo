package com.weiboreopen.app.media

import android.content.pm.PackageManager
import android.os.Looper
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.weiboreopen.core.Playback
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.SingleExoPlayerManager
import com.weiboreopen.core.WeiboAjaxClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PipVideoSurfaceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun enteringAndExpandingPipKeepTheSameAttachedVideoOutputAndMedia() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val origin = server.url("/").toString().trimEnd('/')
            val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), origin) { "test" }
            val videos = listOf(PostMedia.Video(null, listOf(Playback("$origin/media/a.mp4", "720p", 1280, 720))))
            val inPip = mutableStateOf(false)
            lateinit var root: View
            try {
                compose.setContent {
                    val view = LocalView.current
                    SideEffect { root = view.rootView }
                    MaterialTheme {
                        MultiVideoPlayerOverlay(
                            videos,
                            0,
                            manager,
                            VideoPlayerActions({}, {}, {}, { null }),
                            defaultFullscreen = false,
                            inPictureInPictureMode = inPip.value,
                        )
                    }
                }
                lateinit var output: View
                var playbackId = 0L
                compose.runOnIdle {
                    output = root.videoOutputs().single()
                    assertTrue(output is TextureView)
                    playbackId = manager.playbackSessionId
                    inPip.value = true
                }
                compose.runOnIdle {
                    assertSame(output, root.videoOutputs().single())
                    assertEquals(playbackId, manager.playbackSessionId)
                    inPip.value = false
                }
                compose.runOnIdle {
                    assertSame(output, root.videoOutputs().single())
                    assertEquals(playbackId, manager.playbackSessionId)
                }
            } finally {
                compose.runOnIdle { manager.release() }
            }
        }
    }

    @Test
    fun qualityMenuAnnouncesTheCurrentOptionAfterSwitching() {
        val low = Playback("low", "480p", 854, 480)
        val high = Playback("high", "720p", 1280, 720)
        val current = mutableStateOf(high)
        val catalog = VideoQualities()
        catalog.playing(low, true)
        catalog.playing(high, true)
        compose.setContent {
            MaterialTheme {
                VideoQualityCard(catalog.choices(current.value), current.value) {
                    current.value = it
                }
            }
        }
        qualityOption("720P").assertIsSelected()
        qualityOption("480P").assertIsNotSelected().performClick()
        qualityOption("480P").assertIsSelected()
        qualityOption("720P").assertIsNotSelected()
    }

    private fun qualityOption(label: String) = compose.onNode(hasText(label) and hasTestTag("videoQuality"))

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowVideoTransportKeepsPlayNearLeadingEdgeAndAllTargetsVisible() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val origin = server.url("/").toString().trimEnd('/')
            val manager = SingleExoPlayerManager(app, origin) { "test" }
            val videos = listOf(PostMedia.Video(null, listOf(Playback("$origin/media/a.mp4", "720p", 1280, 720))))
            try {
                compose.setContent {
                    MaterialTheme {
                        MultiVideoPlayerOverlay(
                            videos,
                            0,
                            manager,
                            VideoPlayerActions({}, {}, {}, { null }),
                            defaultFullscreen = false,
                            onRequestPip = { true },
                        )
                    }
                }
                val transport = compose.onNodeWithTag("videoTransport")
                val pill = transport.getBoundsInRoot()
                val play = compose.onNode(hasContentDescription("播放") or hasContentDescription("暂停"))
                val speed = compose.onNodeWithText("1×")
                val mute = compose.onNodeWithContentDescription("静音播放")
                val fullscreen = compose.onNodeWithContentDescription("切换全屏")
                val pip = compose.onNodeWithContentDescription("画中画")
                assertTrue(pip.assertIsDisplayed().getBoundsInRoot().bottom < pill.top)
                val controls = listOf(play, speed, mute, fullscreen, pip)
                controls.forEach { control ->
                    val bounds = control.assertIsDisplayed().getBoundsInRoot()
                    assertTrue(bounds.right - bounds.left >= 48.dp)
                    assertTrue(bounds.bottom - bounds.top >= 48.dp)
                    assertTrue(bounds.left >= pill.left && bounds.right <= pill.right)
                }
                assertTrue(play.getBoundsInRoot().let { it.right - it.left >= 56.dp })
                assertTrue(speed.getBoundsInRoot().let { it.right - it.left >= 60.dp })
                for (label in listOf("1.25×", "1.5×", "2×", "1×")) {
                    compose.onNodeWithTag("videoSpeed").performClick()
                    compose.onNodeWithContentDescription("倍速 $label").assertIsDisplayed()
                }
                assertTrue(play.getBoundsInRoot().right <= speed.getBoundsInRoot().left)
                assertTrue(speed.getBoundsInRoot().right <= mute.getBoundsInRoot().left)
                assertTrue(mute.getBoundsInRoot().right <= fullscreen.getBoundsInRoot().left)
                compose.onNodeWithContentDescription("更多视频选项").assertIsDisplayed().performClick()
                compose.onNodeWithText("720P").assertIsDisplayed()
                compose.onNodeWithText("1.5×").assertIsDisplayed().performClick()
                compose.onNodeWithText("静音").assertIsDisplayed()
                compose.onNodeWithText("画中画").assertDoesNotExist()
                compose.onNodeWithText("保存视频").assertIsDisplayed()
                compose.onNodeWithText("投屏播放").assertIsDisplayed()
                compose.onNodeWithText("静音").performClick()
                compose.onNodeWithText("1.5×").assertIsDisplayed()
            } finally {
                compose.runOnIdle { manager.release() }
            }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun mixedClipsOnlyOfferRotationForLandscapeMedia() {
        MockWebServer().use { server ->
            val origin = server.url("/").toString().trimEnd('/')
            val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), origin) { "test" }
            val videos =
                listOf(1280, 480, 720).map { width ->
                    server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
                    PostMedia.Video(null, listOf(Playback("$origin/$width.mp4", "720p", width, 720)))
                }
            try {
                compose.setContent {
                    MaterialTheme {
                        MultiVideoPlayerOverlay(
                            videos,
                            0,
                            manager,
                            VideoPlayerActions({}, {}, {}, { null }),
                            defaultFullscreen = false,
                        )
                    }
                }
                val rotate = compose.onNodeWithContentDescription("切换全屏")
                val right = compose.onNodeWithTag("videoTransport").getBoundsInRoot().right
                val bounds = rotate.assertIsDisplayed().getBoundsInRoot()
                assertTrue(bounds.right <= right && bounds.right - bounds.left >= 48.dp)
                compose.onNodeWithContentDescription("下一段").performClick()
                compose.onNodeWithText("2 / 3").assertIsDisplayed()
                rotate.assertDoesNotExist()
                selectClip(3)
                compose.onNodeWithText("3 / 3").assertIsDisplayed()
                rotate.assertDoesNotExist()
                selectClip(1)
                rotate.assertIsDisplayed()
            } finally {
                compose.runOnIdle { manager.release() }
            }
        }
    }

    @Test
    fun forbiddenManagedVideoDoesNotRefreshOrReloadWhenSelectingTheClipAgain() = verifyDeniedVideo(403)

    @Test
    fun requestTooLongManagedVideoDoesNotRefreshOrReloadWhenSelectingTheClipAgain() = verifyDeniedVideo(414)

    @Test
    fun unauthorizedManagedVideoShowsVerificationActionWithoutRefetching() = verifyDeniedVideo(401)

    private fun selectClip(number: Int) {
        compose.onNodeWithContentDescription("选段").performClick()
        compose.onNodeWithText("视频 $number").performClick()
    }

    private fun verifyDeniedVideo(status: Int) {
        MockWebServer().use { server ->
            val requests = AtomicInteger()
            val detailRequests = AtomicInteger()
            server.dispatcher = deniedClipDispatcher(requests, detailRequests, status)
            server.start()
            val origin = "http://127.0.0.1:${server.port}"
            val api = WeiboAjaxClient(origin, allowLoopback = true)
            val urls = listOf("$origin/media/denied.mp4", "$origin/media/other.mp4")
            val videos = urls.map { PostMedia.Video(null, listOf(Playback(it, "720p", 1280, 720))) }
            val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), origin) { "test" }
            val refreshes = AtomicInteger()
            val loginRequests = AtomicInteger()
            val actions =
                VideoPlayerActions(
                    {},
                    {},
                    {},
                    {
                        api.show("985")
                        null
                    },
                    onPlayClip = { index, _ ->
                        manager.play(urls, index) {
                            refreshes.incrementAndGet()
                            api.show("985")
                            emptyList()
                        }
                    },
                    onOfficialLogin = { loginRequests.incrementAndGet() },
                )
            try {
                compose.setContent {
                    MaterialTheme { MultiVideoPlayerOverlay(videos, 0, manager, actions, defaultFullscreen = false) }
                }
                assertDeniedVideoBehavior(
                    server,
                    status == 401,
                    manager,
                    listOf(requests, refreshes, detailRequests, loginRequests),
                )
            } finally {
                compose.runOnIdle { manager.release() }
            }
        }
    }

    private fun assertDeniedVideoBehavior(
        server: MockWebServer,
        verification: Boolean,
        manager: SingleExoPlayerManager,
        counters: List<AtomicInteger>,
    ) {
        val requests = counters[0]
        val refreshes = counters[1]
        val detailRequests = counters[2]
        val loginRequests = counters[3]
        val message = if (verification) "视频需要官方验证" else "当前视频暂不可播"
        awaitVideoDenial(message)
        assertEquals(1, requests.get())
        assertEquals(0, refreshes.get())
        assertEquals(0, detailRequests.get())
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithText("刷新并重试").assertDoesNotExist()
        compose.onNodeWithText("前往官方登录").assertDoesNotExist()
        if (!verification) compose.onNodeWithText("前往验证").assertDoesNotExist()
        selectClip(2)
        compose.waitUntil(5_000) { server.requestCount > requests.get() }
        selectClip(1)
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.runOnIdle { assertEquals(false, manager.hasActiveMedia) }
        assertEquals(1, requests.get())
        assertEquals(0, refreshes.get())
        assertEquals(0, loginRequests.get())
        if (verification) {
            compose.onNodeWithText("前往验证").performClick()
            assertEquals(1, loginRequests.get())
        }
        assertEquals(1, requests.get())
        assertEquals(0, detailRequests.get())
    }

    private fun awaitVideoDenial(message: String) {
        compose.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("刷新并重试").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun deniedClipDispatcher(
        requests: AtomicInteger,
        detailRequests: AtomicInteger,
        status: Int,
    ): Dispatcher =
        object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                when (request.path) {
                    "/media/denied.mp4" -> {
                        requests.incrementAndGet()
                        MockResponse().setResponseCode(status)
                    }

                    "/ajax/statuses/show?id=985" -> {
                        detailRequests.incrementAndGet()
                        MockResponse().setBody("{}")
                    }

                    else -> MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                }
        }

    private fun View.videoOutputs(): List<View> =
        when (this) {
            is SurfaceView, is TextureView -> listOf(this)
            is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).videoOutputs() }
            else -> emptyList()
        }
}
