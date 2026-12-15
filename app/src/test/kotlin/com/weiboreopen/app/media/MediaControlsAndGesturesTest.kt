package com.weiboreopen.app.media

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaControlsAndGesturesTest {
    @Test
    fun fullscreenOrientationWaitsForDimensionsAndKeepsPortraitVideosPortrait() {
        assertEquals(null, fullscreenVideoOrientation(false, 2f))
        assertEquals(null, fullscreenVideoOrientation(true, null))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, fullscreenVideoOrientation(true, 16f / 9f))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, fullscreenVideoOrientation(true, 9f / 16f))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, fullscreenVideoOrientation(true, 1f))
    }

    @Test
    fun autoCloseRequiresCurrentClipEndedAndWaitsUntilPipReturns() {
        assertTrue(shouldCloseEndedVideo(enabled = true, ended = true, inPictureInPictureMode = false))
        assertFalse(shouldCloseEndedVideo(enabled = false, ended = true, inPictureInPictureMode = false))
        assertFalse(shouldCloseEndedVideo(enabled = true, ended = false, inPictureInPictureMode = false))
        assertFalse(shouldCloseEndedVideo(enabled = true, ended = true, inPictureInPictureMode = true))
    }

    @Test
    fun aspectRatioPreservesValidDimensionsAndClampsExtremeVideos() {
        assertEquals(1920 to 1080, safePipAspectRatio(1920, 1080))
        assertEquals(16 to 9, safePipAspectRatio(0, 1080))
        assertEquals(16 to 9, safePipAspectRatio(1080, -1))
        for ((width, height) in listOf(1 to 1000, 1000 to 1, 42 to 100, 238 to 100)) {
            val (w, h) = safePipAspectRatio(width, height)
            assertTrue(w.toDouble() / h > 0.42 && w.toDouble() / h < 2.38)
        }
    }

    @Test
    fun gestureAxisExcludesEdgesAndWaitsForSlop() {
        assertEquals(VideoGestureAxis.None, lockGestureAxis(100f, 0f, 31f, 400f, 8f))
        assertEquals(VideoGestureAxis.None, lockGestureAxis(100f, 0f, 369f, 400f, 8f))
        assertEquals(VideoGestureAxis.None, lockGestureAxis(4f, 4f, 100f, 400f, 8f))
        assertEquals(VideoGestureAxis.Seek, lockGestureAxis(20f, 10f, 100f, 400f, 8f))
        assertEquals(VideoGestureAxis.Brightness, lockGestureAxis(1f, -20f, 100f, 400f, 8f))
        assertEquals(VideoGestureAxis.Volume, lockGestureAxis(1f, 20f, 300f, 400f, 8f))
    }

    @Test
    fun seekUsesNinetySecondsOrShorterDurationAndClamps() {
        assertEquals(120_000L, computeSeekPreviewMs(30_000L, 200_000L, 400f, 400f))
        assertEquals(15_000L, computeSeekPreviewMs(0L, 30_000L, 200f, 400f))
        assertEquals(0L, computeSeekPreviewMs(10_000L, 100_000L, -400f, 400f))
        assertEquals(100_000L, computeSeekPreviewMs(90_000L, 100_000L, 400f, 400f))
        assertEquals(0L, computeSeekPreviewMs(30_000L, 0L, 400f, 400f))
    }

    @Test
    fun brightnessAndVolumeIncreaseUpwardAndClamp() {
        assertEquals(0.75f, clampBrightness(0.5f, -100f, 400f), 0.0001f)
        assertEquals(0.05f, clampBrightness(0.5f, 400f, 400f), 0.0001f)
        assertEquals(1f, clampBrightness(0.5f, -400f, 400f), 0.0001f)
        assertEquals(10, computeVolumeIndex(5, 20, -100f, 400f))
        assertEquals(0, computeVolumeIndex(5, 20, 400f, 400f))
        assertEquals(20, computeVolumeIndex(5, 20, -400f, 400f))
        assertEquals(0, computeVolumeIndex(0, 0, -400f, 400f))
    }

    @Test
    fun batchSaveIsOptIn() {
        val actions = ImageViewerActions({}, {}, {})
        assertEquals(null, actions.onSaveAllImages)
    }
}
