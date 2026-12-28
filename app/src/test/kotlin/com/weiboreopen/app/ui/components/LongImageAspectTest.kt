package com.weiboreopen.app.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.weiboreopen.core.LongImageMediaMode
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LongImageAspectTest {
    @Test
    fun portraitCircleRetainsAspectRatioInBothModes() {
        val source = Bitmap.createBitmap(480, 960, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.BLUE)
        Canvas(source).drawCircle(240f, 480f, 159f, Paint().apply { color = Color.RED })
        val originalRatio = redRatio(source)
        try {
            for (mode in LongImageMediaMode.entries) {
                val png =
                    renderStatusLongImagePng(
                        document = LongImageDocument("作者", "今天", "正文"),
                        darkTheme = false,
                        bitmaps = listOf(source),
                        mediaMode = mode,
                    )
                val exported = BitmapFactory.decodeByteArray(png, 0, png.size)
                try {
                    val exportedRatio = redRatio(exported)
                    assertTrue(
                        "mode=$mode source circle ratio=$originalRatio, exported marker ratio=$exportedRatio",
                        kotlin.math.abs(originalRatio - exportedRatio) < 0.02,
                    )
                } finally {
                    exported.recycle()
                }
            }
        } finally {
            source.recycle()
        }
    }

    @Test
    fun nineImagesRenderAllTilesAndExpandedIsTallerThanThumbnail() {
        val colors =
            listOf(
                Color.RED,
                Color.GREEN,
                Color.BLUE,
                Color.YELLOW,
                Color.CYAN,
                Color.MAGENTA,
                0xFFFF8800.toInt(),
                0xFF0088FF.toInt(),
                0xFF8800FF.toInt(),
            )
        val sources =
            colors.map { tint ->
                Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(tint) }
            }
        try {
            val doc = LongImageDocument("作者", "今天", "九图测试")
            val thumbPng = renderStatusLongImagePng(doc, false, sources, mediaMode = LongImageMediaMode.Thumbnail)
            val expandedPng = renderStatusLongImagePng(doc, false, sources, mediaMode = LongImageMediaMode.Expanded)
            val thumb = BitmapFactory.decodeByteArray(thumbPng, 0, thumbPng.size)
            val expanded = BitmapFactory.decodeByteArray(expandedPng, 0, expandedPng.size)
            try {
                // Ninth image color must be drawn (proving zero 4-image truncation).
                assertTrue("9th tile color missing in thumbnail mode", containsColor(thumb, colors.last()))
                assertTrue("9th image color missing in expanded mode", containsColor(expanded, colors.last()))
                assertTrue(
                    "expanded (${expanded.height}) should be much taller than thumbnail (${thumb.height})",
                    expanded.height > thumb.height * 2,
                )
            } finally {
                thumb.recycle()
                expanded.recycle()
            }
        } finally {
            sources.forEach(Bitmap::recycle)
        }
    }

    @Test
    fun singleAndCroppedThumbnailsHaveTwelvePixelRoundedCorners() {
        val source = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        try {
            for (count in listOf(1, 2, 4)) {
                val doc = LongImageDocument("作者", "今天", "正文")
                val png = renderStatusLongImagePng(doc, false, List(count) { source })
                val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size)
                try {
                    val left = (bitmap.width - LONG_IMAGE_CONTENT_WIDTH) / 2
                    val top = (0 until bitmap.height).first { bitmap.getPixel(left + 12, it) == Color.RED }
                    assertTrue(bitmap.getPixel(left, top) != Color.RED)
                    assertTrue(bitmap.getPixel(left + 1, top + 1) != Color.RED)
                    assertTrue(bitmap.getPixel(left + 1, top + 5) != Color.RED)
                    assertTrue(bitmap.getPixel(left + 4, top + 4) == Color.RED)
                    assertTrue(bitmap.getPixel(left, top + 12) == Color.RED)
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            source.recycle()
        }
    }

    @Test
    fun quoteImagesRenderInsideQuoteCard() {
        val quoteImg = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        try {
            val doc = LongImageDocument("转发者", "今天", "转发评论", "原作者", "原帖文字")
            val withoutMedia = renderStatusLongImagePng(doc, false)
            val withQuoteMedia = renderStatusLongImagePng(doc, false, quoteBitmaps = listOf(quoteImg))
            val plain = BitmapFactory.decodeByteArray(withoutMedia, 0, withoutMedia.size)
            val quoted = BitmapFactory.decodeByteArray(withQuoteMedia, 0, withQuoteMedia.size)
            try {
                assertTrue(quoted.height > plain.height)
                assertTrue("quote image color missing", containsColor(quoted, Color.MAGENTA))
                val left = (quoted.width - LONG_IMAGE_CONTENT_WIDTH) / 2
                val center = quoted.width / 2
                val top = (0 until quoted.height).first { quoted.getPixel(center, it) != Color.WHITE }
                assertTrue(quoted.getPixel(left + 4, top + 4) == Color.WHITE)
                assertTrue(quoted.getPixel(left + 7, top + 7) == quoted.getPixel(center, top))
            } finally {
                plain.recycle()
                quoted.recycle()
            }
        } finally {
            quoteImg.recycle()
        }
    }

    private fun containsColor(
        bitmap: Bitmap,
        target: Int,
    ): Boolean {
        for (y in 0 until bitmap.height step 4) {
            for (x in 0 until bitmap.width step 4) {
                if (bitmap.getPixel(x, y) == target) return true
            }
        }
        return false
    }

    private fun redRatio(bitmap: Bitmap): Double {
        var left = bitmap.width
        var right = -1
        var top = bitmap.height
        var bottom = -1
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if (bitmap.getPixel(x, y) == Color.RED) {
                    left = minOf(left, x)
                    right = maxOf(right, x)
                    top = minOf(top, y)
                    bottom = maxOf(bottom, y)
                }
            }
        }
        assertTrue("red marker must be present", right >= left && bottom >= top)
        return (right - left + 1).toDouble() / (bottom - top + 1)
    }
}
