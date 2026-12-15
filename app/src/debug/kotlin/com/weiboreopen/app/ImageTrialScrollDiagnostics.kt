package com.weiboreopen.app

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

internal class ImageTrialScrollDiagnostics : ReadingDiagnostics {
    override val timelineInput =
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                report("phase=touch action=down")
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
                report("phase=touch action=up")
            }
        }

    override suspend fun observe(list: LazyListState) {
        snapshotFlow {
            val layout = list.layoutInfo
            ScrollSample(
                list.isScrollInProgress,
                layout.visibleItemsInfo.any {
                    it.key == "post:988" &&
                        it.offset < layout.viewportEndOffset &&
                        it.offset + it.size > layout.viewportStartOffset
                },
            )
        }.collect { sample ->
            report("phase=feed scrolling=${sample.scrolling} target=${sample.targetVisible}")
        }
    }

    override fun before(
        list: LazyListState,
        anchor: OrderSwitchAnchor,
    ) = Unit

    override fun restored(
        list: LazyListState,
        index: Int,
        anchor: OrderSwitchAnchor,
        requested: Int,
        consumed: Float,
    ) = Unit

    // The timeline owns the effect and pointer observer and cancels them on disposal.
    override fun stop() = Unit

    private fun report(event: String) {
        Log.d("WeiboFixture", "image_trial $event ns=${SystemClock.elapsedRealtimeNanos()}")
    }

    private data class ScrollSample(
        val scrolling: Boolean,
        val targetVisible: Boolean,
    )
}
