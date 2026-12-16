package com.weiboreopen.app.design

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow

@Stable
internal class PressMenuState {
    private var down = Offset.Unspecified
    private var coordinates: LayoutCoordinates? = null
    private var origin by mutableStateOf(Offset.Zero)
    var anchor by mutableStateOf(Offset.Unspecified)
        private set
    var expanded by mutableStateOf(false)
        private set

    private var pressOrigin = Offset.Zero

    val localAnchor: Offset get() = if (anchor.isSpecified) anchor - origin else Offset.Unspecified

    fun open() {
        origin = coordinates?.takeIf { it.isAttached }?.positionInWindow() ?: pressOrigin
        anchor = if (down.isSpecified) down + pressOrigin else Offset.Unspecified
        expanded = true
    }

    fun dismiss() {
        // Keep the committed anchor in place during Material's exit animation.
        expanded = false
    }

    val pressObserver =
        Modifier
            .onGloballyPositioned {
                coordinates = it
                if (expanded) origin = it.positionInWindow()
            }.pointerInput(this) {
                awaitEachGesture {
                    down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).position
                    pressOrigin = coordinates?.positionInWindow() ?: Offset.Zero
                    try {
                        // Skip the consumed down and observe cancellation without claiming the gesture.
                        awaitPointerEvent(PointerEventPass.Final)
                        waitForUpOrCancellation()
                    } finally {
                        down = Offset.Unspecified
                    }
                }
            }
}
