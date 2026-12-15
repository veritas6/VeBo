package com.weiboreopen.app.ui.components

import android.graphics.BitmapFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LongImageLimitTest {
    @Test
    fun bodyBeyondLineLimitIsRejected() {
        val document = LongImageDocument("作者", "今天", (1..73).joinToString("\n") { "正文$it" })
        assertThrows(IllegalArgumentException::class.java) { renderStatusLongImagePng(document, false) }
    }

    @Test
    fun quoteBeyondLineLimitIsRejected() {
        val document = LongImageDocument("作者", "今天", "正文", "引用", (1..44).joinToString("\n") { "引用$it" })
        assertThrows(IllegalArgumentException::class.java) { renderStatusLongImagePng(document, false) }
    }

    @Test
    fun totalHeightBudgetRejectsOnePixelLessThanCompleteImage() {
        val document = LongImageDocument("作者", "今天", "正文\n末段", "引用", "原文")
        val complete = renderStatusLongImagePng(document, false)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(complete, 0, complete.size, bounds)
        assertEquals(1080, bounds.outWidth)
        assertArrayEquals(complete, renderStatusLongImagePng(document, false, maxHeight = bounds.outHeight))
        assertThrows(IllegalArgumentException::class.java) {
            renderStatusLongImagePng(document, false, maxHeight = bounds.outHeight - 1)
        }
    }
}
