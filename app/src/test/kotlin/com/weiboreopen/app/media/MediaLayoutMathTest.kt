package com.weiboreopen.app.media

import com.weiboreopen.core.PictureFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaLayoutMathTest {
    @Test
    fun singlePictureUsesItsAspectRatioWithinTheFeedBounds() {
        assertEquals(GridLayout(1, 1, 1.5f), mediaGridLayout(1, 1.5f))
        assertEquals(GridLayout(1, 1, 0.75f), mediaGridLayout(1, 0.2f))
        assertEquals(GridLayout(1, 1, 2f), mediaGridLayout(1, 4f))
        assertTrue(isLongPicture(0.2f))
        assertFalse(isLongPicture(0.75f))
    }

    @Test
    fun longPictureBadgeStartsAtTwoAndAHalfTimesTheWidth() {
        for (height in listOf(0, 1080, 1440, 1620, 1920, 2160, 2400, 2699)) {
            assertFalse("1080 x $height", isLongPicture(mediaAspect(1080, height)))
        }
        for (height in listOf(2700, 2701, 5400)) {
            assertTrue("1080 x $height", isLongPicture(mediaAspect(1080, height)))
        }
        assertFalse(isLongPicture(mediaAspect(720, 1799)))
        assertTrue(isLongPicture(mediaAspect(720, 1800)))
        assertFalse(isLongPicture(null))
    }

    @Test
    fun singlePreviewWidthBoundsSquareAndPortraitImagesWithoutOversizing() {
        val portraitWidth = singleMediaPreviewWidth(maxWidthDp = 360f, aspect = 0.75f)
        val squareWidth = singleMediaPreviewWidth(maxWidthDp = 360f, aspect = 1f)
        val landscapeWidth = singleMediaPreviewWidth(maxWidthDp = 360f, aspect = 16f / 9f)

        assertEquals(147f, portraitWidth, 0.5f)
        assertEquals(224f, squareWidth, 0.5f)
        assertEquals(360f, landscapeWidth, 0.5f)
        assertTrue(squareWidth < 240f)
        assertTrue(portraitWidth / 0.75f < squareWidth)
    }

    @Test
    fun fourPicturesWrapAfterThirdAndNineFillThreeRows() {
        assertEquals(GridLayout(3, 2, 1f), mediaGridLayout(4))
        assertEquals(GridLayout(3, 3, 1f), mediaGridLayout(9))
    }

    @Test
    fun incompleteRowsKeepTheSameColumnWidths() {
        assertEquals(GridLayout(3, 1, 1f), mediaGridLayout(2))
        assertEquals(GridLayout(3, 1, 1f), mediaGridLayout(3))
        assertEquals(GridLayout(3, 2, 1f), mediaGridLayout(5))
        assertEquals(GridLayout(3, 2, 1f), mediaGridLayout(6))
        assertEquals(GridLayout(3, 3, 1f), mediaGridLayout(7))
        assertEquals(GridLayout(0, 0, 1f), mediaGridLayout(0))
    }

    @Test
    fun cropCentersTheFocusRectangleOnTheAxisWithOverflow() {
        val bias = focusBias(PictureFocus(0.5f, 0.1f, 0.25f, 0.4f), 2f, 1f)

        assertEquals(MediaOffset(0.5f, 0f), bias)
    }

    @Test
    fun cropBiasClampsInvalidCoordinatesAndIgnoresPreCroppedPictures() {
        val top = PictureFocus(Float.NaN, -0.1f)
        val bottom = PictureFocus(1.5f, 1.1f)

        assertEquals(MediaOffset(0f, -1f), focusBias(top, 0.5f, 1f))
        assertEquals(MediaOffset(0f, 1f), focusBias(bottom, 0.5f, 1f))
        assertEquals(MediaOffset(0f, 0f), focusBias(bottom, 0.5f, 1f, alreadyCropped = true))
        assertEquals(MediaOffset(0f, 0f), focusBias(PictureFocus(null, null), 0.5f, 1f))
    }

    @Test
    fun resolutionLabelsPreserveTheCodecAndHaveFriendlyFallbacks() {
        assertEquals("1080P", playbackLabel("mp4_1080p_mp4"))
        assertEquals("1080P HEVC", playbackLabel("hevc_mp4_1080p"))
        assertEquals("720P", playbackLabel("mp4_720p_mp4"))
        assertEquals("高清 HEVC", playbackLabel("h265_mp4_hd"))
        assertEquals("标清", playbackLabel("mp4_sd_url"))
        assertEquals("高清", playbackLabel("高清"))
        assertEquals("HEVC", playbackLabel("hevc"))
        assertEquals("480P", playbackLabel(null, 480))
        assertEquals("默认", playbackLabel("unknown"))
    }

    @Test
    fun zoomBoundsUseTheFittedImageAndAllowPanningOnlyOnOverflowingAxes() {
        val fitted = fitMediaSize(MediaSize(400f, 800f), aspect = 2f)
        val offset = clampPan(MediaOffset(-900f, 900f), clampZoom(9f), fitted, MediaSize(400f, 800f))

        assertEquals(MediaSize(400f, 200f), fitted)
        assertEquals(4f, clampZoom(9f), 0f)
        assertEquals(1f, clampZoom(0.3f), 0f)
        assertEquals(MediaOffset(-600f, 0f), offset)
        assertEquals(MediaOffset(0f, 0f), clampPan(offset, 1f, fitted, MediaSize(400f, 800f)))
    }
}
