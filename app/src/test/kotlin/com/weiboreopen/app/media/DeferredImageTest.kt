package com.weiboreopen.app.media

import android.graphics.Bitmap
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.ReaderStyle
import com.weiboreopen.app.rememberTimelineImageMotion
import com.weiboreopen.core.MediaReadingPreferences
import com.weiboreopen.core.PictureReadingPreferences
import com.weiboreopen.core.PostMedia
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeferredImageTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var list: LazyListState
    private lateinit var scope: CoroutineScope

    @OptIn(DelicateCoilApi::class)
    @Test
    fun freshTileWaitsForIdleAndStartedRequestSurvivesNextScroll() {
        val starts = AtomicInteger()
        val completions = AtomicInteger()
        val completeFetch = CompletableDeferred<Unit>()
        val loader =
            ImageLoader
                .Builder(RuntimeEnvironment.getApplication())
                .memoryCache(null)
                .diskCache(null)
                .components { add(CountingFetcher(starts, completions, completeFetch)) }
                .build()
        SingletonImageLoader.setUnsafe(loader)
        try {
            showFeed()
            val firstScroll = beginScroll { list.layoutInfo.viewportSize.height * 6f }
            compose.onNodeWithContentDescription("查看图片 1").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(true, list.isScrollInProgress)
                assertEquals(0, starts.get())
            }
            firstScroll.complete(Unit)
            compose.waitUntil(timeoutMillis = 5000) { starts.get() == 1 }
            val nextScroll = beginScroll { -12f }
            compose.runOnIdle {
                assertEquals(true, list.isScrollInProgress)
                assertEquals(1, starts.get())
            }
            nextScroll.complete(Unit)
            completeFetch.complete(Unit)
            compose.waitUntil(timeoutMillis = 5000) { completions.get() == 1 }
            assertEquals(1, starts.get())
        } finally {
            completeFetch.complete(Unit)
            loader.shutdown()
            SingletonImageLoader.reset()
        }
    }

    @Test
    fun releaseDoesNotStartImageBeforeOrDuringFling() =
        withCountingLoader { starts ->
            val preFlingEntered = CompletableDeferred<Unit>()
            val releasePreFling = CompletableDeferred<Unit>()
            val flingEntered = CompletableDeferred<Unit>()
            val releaseFling = CompletableDeferred<Unit>()
            val hold =
                object : NestedScrollConnection {
                    override suspend fun onPreFling(available: Velocity): Velocity {
                        preFlingEntered.complete(Unit)
                        releasePreFling.await()
                        return Velocity.Zero
                    }
                }
            val fling =
                object : FlingBehavior {
                    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
                        scrollBy(8f)
                        flingEntered.complete(Unit)
                        releaseFling.await()
                        return 0f
                    }
                }
            showFeed(spacerCount = 1, modifier = Modifier.nestedScroll(hold), fling = fling)
            try {
                compose.onNodeWithTag("image-feed").performTouchInput {
                    down(percentOffset(0.5f, 0.7f))
                    moveTo(percentOffset(0.5f, 0.15f), delayMillis = 300)
                }
                compose.onNodeWithContentDescription("查看图片 1").assertIsDisplayed()
                compose.runOnIdle {
                    assertEquals(true, list.isScrollInProgress)
                    assertEquals(0, starts.get())
                }
                compose.onNodeWithTag("image-feed").performTouchInput { up() }
                compose.waitUntil(timeoutMillis = 5000) { preFlingEntered.isCompleted && !list.isScrollInProgress }
                compose.runOnIdle { assertEquals("requests before fling starts", 0, starts.get()) }
                releasePreFling.complete(Unit)
                compose.waitUntil(timeoutMillis = 5000) { flingEntered.isCompleted && list.isScrollInProgress }
                compose.runOnIdle { assertEquals("requests during fling", 0, starts.get()) }
                releaseFling.complete(Unit)
                compose.waitUntil(timeoutMillis = 5000) { starts.get() == 1 }
            } finally {
                releasePreFling.complete(Unit)
                releaseFling.complete(Unit)
            }
        }

    @Test
    fun composedImageBelowViewportWaitsUntilVisible() =
        withCountingLoader { starts ->
            showFeed(spacerCount = 0, tileInset = 400)
            compose.runOnIdle { assertEquals("requests for an offscreen image", 0, starts.get()) }
            val scroll =
                beginScroll {
                    val height = list.layoutInfo.viewportSize.height
                    height.toFloat()
                }
            scroll.complete(Unit)
            compose.onNodeWithContentDescription("查看图片 1").assertIsDisplayed()
            compose.waitUntil(timeoutMillis = 5000) { starts.get() == 1 }
        }

    @Test
    fun disablingDeferralLoadsWhileListIsMoving() =
        withCountingLoader { starts ->
            showFeed(defer = false)
            val firstScroll = beginScroll { list.layoutInfo.viewportSize.height * 6f }
            try {
                compose.onNodeWithContentDescription("查看图片 1").assertIsDisplayed()
                compose.waitUntil(timeoutMillis = 5000) { starts.get() == 1 }
                compose.runOnIdle { assertEquals(true, list.isScrollInProgress) }
            } finally {
                firstScroll.complete(Unit)
            }
        }

    @OptIn(DelicateCoilApi::class)
    private fun withCountingLoader(block: (AtomicInteger) -> Unit) {
        val starts = AtomicInteger()
        val loader =
            ImageLoader
                .Builder(RuntimeEnvironment.getApplication())
                .memoryCache(null)
                .diskCache(null)
                .components { add(CountingFetcher(starts, AtomicInteger(), CompletableDeferred(Unit))) }
                .build()
        SingletonImageLoader.setUnsafe(loader)
        try {
            block(starts)
        } finally {
            loader.shutdown()
            SingletonImageLoader.reset()
        }
    }

    private fun showFeed(
        spacerCount: Int = 6,
        tileInset: Int = 0,
        defer: Boolean = true,
        modifier: Modifier = Modifier,
        fling: FlingBehavior? = null,
    ) {
        val media = listOf(PostMedia.Picture("counting://fixture/fresh.jpg", null, null))
        val style =
            ReaderStyle(
                mediaReading =
                    MediaReadingPreferences(
                        pictures = PictureReadingPreferences(loadImagesWhenIdle = defer),
                    ),
            )
        compose.setContent {
            MaterialTheme {
                val state = rememberLazyListState()
                val motion = rememberTimelineImageMotion(state)
                list = state
                scope = rememberCoroutineScope()
                CompositionLocalProvider(
                    LocalReaderStyle provides style,
                    LocalTimelineImageMotion provides motion.isMoving,
                ) {
                    LazyColumn(
                        motion.observe(modifier.height(320.dp).fillMaxWidth().testTag("image-feed")),
                        state = state,
                        flingBehavior = fling ?: ScrollableDefaults.flingBehavior(),
                    ) {
                        items(spacerCount, key = { it }, contentType = { "spacer" }) {
                            Box(Modifier.height(320.dp).fillMaxWidth())
                        }
                        item(key = "fresh", contentType = "media") {
                            Column {
                                if (tileInset > 0) Box(Modifier.height(tileInset.dp))
                                MediaGrid(media, onOpenImage = {}, onOpenVideo = {})
                            }
                        }
                    }
                }
            }
        }
    }

    private fun beginScroll(distance: () -> Float): CompletableDeferred<Unit> {
        val release = CompletableDeferred<Unit>()
        compose.runOnIdle {
            scope.launch {
                list.scroll {
                    scrollBy(distance())
                    release.await()
                }
            }
        }
        return release
    }
}

private class CountingFetcher(
    private val starts: AtomicInteger,
    private val completions: AtomicInteger,
    private val completeFetch: CompletableDeferred<Unit>,
) : Fetcher.Factory<Uri> {
    override fun create(
        data: Uri,
        options: Options,
        imageLoader: ImageLoader,
    ): Fetcher? =
        if (data.scheme == "counting") {
            Fetcher {
                starts.incrementAndGet()
                completeFetch.await()
                completions.incrementAndGet()
                ImageFetchResult(
                    Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).asImage(),
                    false,
                    DataSource.MEMORY,
                )
            }
        } else {
            null
        }
}
