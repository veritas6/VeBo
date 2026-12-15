package com.weiboreopen.app.design

import android.view.HapticFeedbackConstants
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class WeiboHapticsTest {
    @Test
    fun disabledPreferenceNeverCallsViewHapticFeedback() {
        val events = mutableListOf<Int>()
        val view =
            object : View(RuntimeEnvironment.getApplication()) {
                override fun performHapticFeedback(feedbackConstant: Int): Boolean {
                    events += feedbackConstant
                    return true
                }
            }
        WeiboHapticType.entries.forEach { WeiboHaptics(view, enabled = false).perform(it) }
        assertEquals(emptyList<Int>(), events)
        WeiboHaptics(view, enabled = true).perform(WeiboHapticType.FavoriteToggle)
        assertEquals(listOf(HapticFeedbackConstants.CONFIRM), events)
    }

    @Test
    fun api33UsesSupportedFeedbackForSegmentAndRefresh() {
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, WeiboHapticType.SegmentSnap.api33Constant())
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, WeiboHapticType.RefreshThreshold.api33Constant())
    }

    @Test
    fun api34AndLaterUseDedicatedFeedback() {
        assertEquals(HapticFeedbackConstants.SEGMENT_TICK, WeiboHapticType.SegmentSnap.api34Constant())
        assertEquals(
            HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE,
            WeiboHapticType.RefreshThreshold.api34Constant(),
        )
    }

    @Test
    fun toggleAndConfirmationFeedbackIsAvailableFromApi33() {
        assertEquals(HapticFeedbackConstants.TEXT_HANDLE_MOVE, WeiboHapticType.LikeToggle.api33Constant())
        assertEquals(HapticFeedbackConstants.CONFIRM, WeiboHapticType.FavoriteToggle.api33Constant())
        assertEquals(HapticFeedbackConstants.LONG_PRESS, WeiboHapticType.DestructiveConfirm.api33Constant())
    }
}
