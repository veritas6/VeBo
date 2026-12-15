package com.weiboreopen.app.media

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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
import com.weiboreopen.core.MediaReadingPreferences
import com.weiboreopen.core.PictureReadingPreferences
import com.weiboreopen.core.PostMedia
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
class MediaGeometryRetentionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun landscapeKeepsMeasuredHeightWhenReenteringDuringScroll() = verifyReentry(320, 180)

    @Test
    fun portraitKeepsMeasuredHeightWhenReenteringDuringScroll() = verifyReentry(180, 320)

    @Test
    fun knownDimensionsWinAndUncachedOrEvictedTierUsesPlaceholder() {
        val picture = PostMedia.Picture("geometry://fixture/full.jpg", null, null, "geometry://fixture/small.jpg")
        val cache = MediaGeometryCache().apply { record(picture.url, 16f / 9f) }
        var known by mutableStateOf(true)
        var small by mutableStateOf(false)
        var shown by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                val style =
                    ReaderStyle(
                        mediaReading =
                            MediaReadingPreferences(
                                pictures =
                                    PictureReadingPreferences(
                                        preferSmallImages = small,
                                        loadImagesWhenIdle = true,
                                    ),
                            ),
                    )
                CompositionLocalProvider(
                    LocalMediaGeometryCache provides cache,
                    LocalReaderStyle provides style,
                    LocalTimelineImageMotion provides { true },
                ) {
                    if (shown) {
                        Box(Modifier.width(320.dp)) {
                            MediaGrid(
                                listOf(picture),
                                onOpenImage = {},
                                onOpenVideo = {},
                                previewMetadata = if (known) mapOf(0 to MediaPreviewMetadata(320, 320)) else emptyMap(),
                            )
                        }
                    }
                }
            }
        }
        val tile = compose.onNodeWithContentDescription("查看图片 1")
        val square = tile.fetchSemanticsNode().boundsInRoot.height
        compose.runOnIdle { known = false }
        val landscape = tile.fetchSemanticsNode().boundsInRoot.height
        assertTrue(landscape < square - 10f)
        compose.runOnIdle { small = true }
        assertEquals(square, tile.fetchSemanticsNode().boundsInRoot.height, 1f)
        compose.runOnIdle { small = false }
        assertEquals(landscape, tile.fetchSemanticsNode().boundsInRoot.height, 1f)
        compose.runOnIdle { shown = false }
        tile.assertDoesNotExist()
        repeat(2048) { cache.record("geometry://fixture/other-$it.jpg", 1f) }
        compose.runOnIdle { shown = true }
        assertEquals(square, tile.fetchSemanticsNode().boundsInRoot.height, 1f)
    }

    @OptIn(DelicateCoilApi::class)
    private fun verifyReentry(
        width: Int,
        height: Int,
    ) {
        val fetcher = GeometryFetcher(width, height)
        val loader =
            ImageLoader
                .Builder(RuntimeEnvironment.getApplication())
                .memoryCache(null)
                .diskCache(null)
                .components { add(fetcher) }
                .build()
        SingletonImageLoader.setUnsafe(loader)
        try {
            verifyMeasuredGeometry(fetcher)
        } finally {
            fetcher.releaseFirst.complete(Unit)
            loader.shutdown()
            SingletonImageLoader.reset()
        }
    }

    private fun verifyMeasuredGeometry(fetcher: GeometryFetcher) {
        var shown by mutableStateOf(true)
        var scrolling by mutableStateOf(false)
        var cache by mutableStateOf(MediaGeometryCache())
        val media = listOf(PostMedia.Picture("geometry://fixture/preview.jpg", null, null))
        compose.setContent {
            MaterialTheme {
                val style =
                    ReaderStyle(
                        mediaReading =
                            MediaReadingPreferences(
                                pictures = PictureReadingPreferences(loadImagesWhenIdle = true),
                            ),
                    )
                CompositionLocalProvider(
                    LocalMediaGeometryCache provides cache,
                    LocalReaderStyle provides style,
                    LocalTimelineImageMotion provides { scrolling },
                ) {
                    if (shown) {
                        Box(Modifier.width(320.dp)) {
                            MediaGrid(media, onOpenImage = {}, onOpenVideo = {})
                        }
                    }
                }
            }
        }
        val tile = compose.onNodeWithContentDescription("查看图片 1")
        compose.waitUntil(5_000) { fetcher.starts.get() == 1 }
        val placeholder = tile.fetchSemanticsNode().boundsInRoot
        fetcher.releaseFirst.complete(Unit)
        compose.waitUntil(5_000) { tile.fetchSemanticsNode().boundsInRoot.height < placeholder.height - 10f }
        val measured = tile.fetchSemanticsNode().boundsInRoot
        assertTrue(measured.height > 0f)
        compose.runOnIdle { shown = false }
        tile.assertDoesNotExist()
        val previousStarts = fetcher.starts.get()
        compose.runOnIdle {
            scrolling = true
            shown = true
        }
        val reentered = tile.fetchSemanticsNode().boundsInRoot
        assertEquals(measured.height, reentered.height, 1f)
        assertEquals(measured.width, reentered.width, 1f)
        assertEquals(previousStarts, fetcher.starts.get())
        compose.runOnIdle { shown = false }
        tile.assertDoesNotExist()
        compose.runOnIdle {
            cache = MediaGeometryCache()
            shown = true
        }
        assertEquals(placeholder.height, tile.fetchSemanticsNode().boundsInRoot.height, 1f)
        assertEquals(previousStarts, fetcher.starts.get())
    }
}

private class GeometryFetcher(
    private val width: Int,
    private val height: Int,
) : Fetcher.Factory<Uri> {
    val starts = AtomicInteger()
    val releaseFirst = CompletableDeferred<Unit>()

    override fun create(
        data: Uri,
        options: Options,
        imageLoader: ImageLoader,
    ): Fetcher? =
        if (data.scheme == "geometry") {
            Fetcher {
                starts.incrementAndGet()
                releaseFirst.await()
                ImageFetchResult(
                    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).asImage(),
                    false,
                    DataSource.MEMORY,
                )
            }
        } else {
            null
        }
}
