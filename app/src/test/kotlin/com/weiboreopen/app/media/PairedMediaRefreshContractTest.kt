package com.weiboreopen.app.media

import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import com.weiboreopen.core.Playback
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.SingleExoPlayerManager
import com.weiboreopen.core.refreshedIn
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PairedMediaRefreshContractTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun expiredAudio() = verifyPair("audio")

    @Test
    fun expiredVideo() = verifyPair("video")

    @Test
    fun missingClipStopsRecovery() = verifyPair("audio", Result.Missing)

    @Test
    fun unchangedPairStopsRecovery() = verifyPair("video", Result.Unchanged)

    private enum class Result { Fresh, Missing, Unchanged }

    private fun verifyPair(
        expired: String,
        result: Result = Result.Fresh,
    ) {
        MockWebServer().use { server ->
            val paths = CopyOnWriteArrayList<String>()
            val bytes = File("../fixtures/sanitized/media/pip-motion-audible.mp4").readBytes()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = requireNotNull(request.path)
                        paths += path
                        return if (path == "/$expired.mp4?old") {
                            MockResponse().setResponseCode(410)
                        } else {
                            MockResponse().setBody(Buffer().write(bytes))
                        }
                    }
                }
            server.start()
            val origin = "http://127.0.0.1:${server.port}"
            val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), origin) { "test" }
            val video = Playback("$origin/video.mp4?old", "hd", 1280, 720)
            val audio = Playback("$origin/audio.mp4?old", "sd", 640, 360)
            val tracks = listOf(audio, video).map { it.copy(url = it.url.replace("?old", "?new")) }
            val original = PostMedia.Video(null, listOf(video, audio), "a")
            val wrong = tracks.map { it.copy(url = it.url.replace("?new", "?wrong")) }
            val unrelated = original.copy(objectId = "b", variants = wrong)
            val updated =
                when (result) {
                    Result.Fresh -> listOf(unrelated, original.copy(variants = tracks))
                    Result.Missing -> listOf(unrelated)
                    Result.Unchanged -> listOf(unrelated, original)
                }
            var refreshes = 0
            try {
                compose.runOnIdle {
                    manager.startPaired(video, audio) {
                        refreshes++
                        original.refreshedIn(updated)
                    }
                    manager.player.seekTo(1234L)
                    manager.player.playWhenReady = false
                }
                compose.waitUntil(20_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    manager.evidence.value.failed ||
                        paths.containsAll(listOf("/video.mp4?new", "/audio.mp4?new"))
                }
                assertTrue(paths.contains("/$expired.mp4?old"))
                assertEquals(1, refreshes)
                assertTrue(paths.none { it.endsWith("?wrong") })
                if (result != Result.Fresh) {
                    assertTrue(manager.evidence.value.failed)
                    assertEquals(1, paths.count { it == "/$expired.mp4?old" })
                    assertTrue(paths.none { it.endsWith("?new") })
                    return
                }
                assertTrue(paths.containsAll(listOf("/video.mp4?new", "/audio.mp4?new")))
                assertEquals(1234L, manager.player.currentPosition)
                assertEquals(false, manager.player.playWhenReady)
            } finally {
                compose.runOnIdle { manager.release() }
            }
        }
    }
}
