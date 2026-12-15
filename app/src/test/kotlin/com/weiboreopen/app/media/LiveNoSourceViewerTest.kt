package com.weiboreopen.app.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.SingleExoPlayerManager
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.weiboImageLoader
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiveNoSourceViewerTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @OptIn(DelicateCoilApi::class)
    @Test
    fun markedLiveWithoutSourceKeepsItsOwnCoverAndNeverRequestsPlayback() {
        MockWebServer().use { server ->
            val app = RuntimeEnvironment.getApplication()
            val accepted = setOf("/media/live-cover-1.jpg", "/media/live-cover.jpg")
            val requests = CopyOnWriteArrayList<String>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        requests.add(path)
                        if (path !in accepted) return MockResponse().setResponseCode(404)
                        val bytes = app.assets.open("sanitized$path").use { it.readBytes() }
                        return MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(bytes))
                    }
                }
            server.start()
            val origin = "http://127.0.0.1:${server.port}"
            val pictures = fixturePictures(origin)
            val loader = weiboImageLoader(app, origin) { "test" }
            val manager = SingleExoPlayerManager(app, origin) { "test" }
            SingletonImageLoader.setUnsafe(loader)
            try {
                compose.setContent {
                    MaterialTheme {
                        FullScreenImageViewer(pictures, 0, manager, ImageViewerActions({}, {}, {}))
                    }
                }
                assertStillPage("1 / 2", Color(65, 125, 65), manager)
                compose.onRoot().performTouchInput { swipeLeft() }
                assertStillPage("2 / 2", Color(128, 128, 128), manager)
                assertEquals(accepted, requests.toSet())
            } finally {
                compose.runOnIdle { manager.release() }
                loader.shutdown()
                SingletonImageLoader.reset()
            }
        }
    }

    private fun fixturePictures(origin: String): List<PostMedia.Picture> {
        val app = RuntimeEnvironment.getApplication()
        val fixture =
            app.assets
                .open("sanitized/live-no-source.json")
                .bufferedReader()
                .use { it.readText() }
        val pictures =
            WeiboPayloads(origin)
                .feed(Json.parseToJsonElement(fixture))
                .posts
                .single()
                .media
                .filterIsInstance<PostMedia.Picture>()
        assertEquals(listOf("$origin/media/live-cover-1.jpg", "$origin/media/live-cover.jpg"), pictures.map { it.url })
        assertTrue(pictures.all { it.livePhoto == null })
        return pictures
    }

    private fun assertStillPage(
        label: String,
        expected: Color,
        manager: SingleExoPlayerManager,
    ) {
        compose.onNodeWithText(label).assertExists()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.runOnIdle { viewCenterMatches(compose.activity.window.decorView, expected) }
        }
        compose.onNodeWithText("LIVE").assertDoesNotExist()
        compose.onNodeWithText("LIVE 重试").assertDoesNotExist()
        compose.onNodeWithText("图片暂时无法加载").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(manager.hasActiveMedia)
            assertNull(manager.player.currentMediaItem)
        }
    }
}

internal fun viewCenterMatches(
    view: View,
    expected: Color,
): Boolean {
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    val center =
        try {
            view.draw(Canvas(bitmap))
            Color(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
        } finally {
            bitmap.recycle()
        }
    return abs(center.red - expected.red) < .08f &&
        abs(center.green - expected.green) < .08f &&
        abs(center.blue - expected.blue) < .08f
}
