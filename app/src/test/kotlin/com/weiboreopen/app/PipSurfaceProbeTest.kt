package com.weiboreopen.app

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class PipSurfaceProbeTest {
    @Test
    fun onlyExactSyntheticMotionUriIsEligible() {
        val fixture = "http://127.0.0.1:18765/media/pip-motion.mp4"
        assertTrue(isPipMotionFixture(Uri.parse(fixture)))
        assertFalse(isPipMotionFixture(null))
        assertFalse(isPipMotionFixture(Uri.parse("$fixture?other=1")))
        assertFalse(isPipMotionFixture(Uri.parse("https://example.test/media/pip-motion.mp4")))
        assertFalse(isPipMotionFixture(Uri.parse("http://127.0.0.1:18765/media/live-motion.mp4")))
    }

    @Test
    fun blackUnknownAndMotionSamplesRemainDistinct() {
        val width = 480
        val height = 270
        val pixels = IntArray(width * height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.BLACK)
            assertEquals("sampled_black", inspectPipFrame(bitmap, pixels).classification)
            bitmap.setPixel(0, 0, Color.WHITE)
            assertEquals("unknown", inspectPipFrame(bitmap, pixels).classification)
            bitmap.eraseColor(Color.GRAY)
            assertEquals("unknown", inspectPipFrame(bitmap, pixels).classification)
            val bars = intArrayOf(Color.RED, Color.GREEN, Color.YELLOW, Color.BLUE, Color.MAGENTA, Color.CYAN)
            val raster = IntArray(width * height) { bars[(it % width) * bars.size / width] }
            bitmap.setPixels(raster, 0, width, 0, 0, width, height)
            val first = inspectPipFrame(bitmap, pixels)
            assertEquals("motion_fixture", first.classification)
            bitmap.setPixel(4, 4, Color.WHITE)
            val second = inspectPipFrame(bitmap, pixels)
            assertEquals("motion_fixture", second.classification)
            assertNotEquals(first.stamp, second.stamp)
        } finally {
            bitmap.recycle()
        }
    }
}
