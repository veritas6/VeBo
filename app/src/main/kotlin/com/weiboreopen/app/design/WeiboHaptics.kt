package com.weiboreopen.app.design

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

enum class WeiboHapticType {
    LikeToggle,
    FavoriteToggle,
    SegmentSnap,
    RefreshThreshold,
    DestructiveConfirm,
}

@Stable
class WeiboHaptics internal constructor(
    private val view: View,
    private val enabled: Boolean = true,
) {
    fun perform(type: WeiboHapticType) {
        if (!enabled) return
        val feedback =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                type.api34Constant()
            } else {
                type.api33Constant()
            }
        view.performHapticFeedback(feedback)
    }
}

@Composable
fun rememberWeiboHaptics(): WeiboHaptics {
    val view = LocalView.current
    val enabled = LocalReaderStyle.current.mediaReading.hapticsEnabled
    return remember(view, enabled) { WeiboHaptics(view, enabled) }
}

internal fun WeiboHapticType.api33Constant(): Int =
    when (this) {
        WeiboHapticType.LikeToggle -> HapticFeedbackConstants.TEXT_HANDLE_MOVE
        WeiboHapticType.FavoriteToggle -> HapticFeedbackConstants.CONFIRM
        WeiboHapticType.SegmentSnap, WeiboHapticType.RefreshThreshold -> HapticFeedbackConstants.CLOCK_TICK
        WeiboHapticType.DestructiveConfirm -> HapticFeedbackConstants.LONG_PRESS
    }

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal fun WeiboHapticType.api34Constant(): Int =
    when (this) {
        WeiboHapticType.SegmentSnap -> HapticFeedbackConstants.SEGMENT_TICK
        WeiboHapticType.RefreshThreshold -> HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
        else -> api33Constant()
    }
