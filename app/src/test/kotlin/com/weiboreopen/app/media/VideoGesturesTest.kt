package com.weiboreopen.app.media

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoGesturesTest {
    @Test
    fun tapsBoostAndSeekNeverReadDeviceLevelsAndLockedAxisReadsOnce() {
        var brightnessReads = 0
        var volumeReads = 0
        val brightness = mutableListOf<Float>()
        val volumes = mutableListOf<Int>()
        val gestures =
            VideoGestures(
                readBrightness = {
                    brightnessReads++
                    0.5f
                },
                readVolume = {
                    volumeReads++
                    5 to 10
                },
                setBrightness = { brightness.add(it) },
                setVolume = { volumes.add(it) },
            )
        gestures.begin(0, 10000)
        gestures.cancel()
        gestures.begin(0, 10000)
        gestures.beginSpeedBoost()
        assertEquals(null, gestures.hud)
        gestures.cancel()
        gestures.begin(0, 10000)
        gestures.update(VideoGestureAxis.Seek, Offset(50f, 0f), 100f, 100f)
        gestures.finish { assertEquals(5000L, it) }
        assertEquals(0, brightnessReads)
        assertEquals(0, volumeReads)

        gestures.begin(0, 10000)
        for (dy in listOf(-1f, -10f, -11f, -10f, 0f)) {
            gestures.update(VideoGestureAxis.Volume, Offset(0f, dy), 100f, 100f)
        }
        assertEquals(0, brightnessReads)
        assertEquals(1, volumeReads)
        assertEquals(listOf(6, 5), volumes)

        gestures.begin(0, 10000)
        for (dy in listOf(-50f, -55f, -60f, 0f)) {
            gestures.update(VideoGestureAxis.Brightness, Offset(0f, dy), 100f, 100f)
        }
        assertEquals(1, brightnessReads)
        assertEquals(1, volumeReads)
        assertEquals(listOf(1f, 0.5f), brightness)
    }
}
