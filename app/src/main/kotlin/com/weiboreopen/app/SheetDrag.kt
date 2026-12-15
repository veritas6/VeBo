package com.weiboreopen.app

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.rememberReducedMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val DISMISS_DP = 96f
private const val FLING_DP = 720f
private const val MIN_FLING_DP = 18f

internal class SheetDrag(
    private val onRelease: SheetDrag.(Float) -> Unit = {},
) {
    var offset by mutableFloatStateOf(0f)
        private set
    private var recovery: Job? = null
    var userDragging = false
        private set

    fun release(velocity: Float) {
        if (!userDragging) return
        userDragging = false
        onRelease(velocity)
    }

    fun pull(
        delta: Float,
        index: Int,
        scrollOffset: Int,
    ): Float {
        val atTop = index == 0 && scrollOffset == 0
        val start = offset
        val end = (start + delta).coerceAtLeast(0f)
        if ((!atTop && !userDragging) || end == start) return 0f
        recovery?.cancel()
        offset = end
        userDragging = offset > 0f
        return offset - start
    }

    fun shouldDismiss(
        velocity: Float,
        density: Float,
    ): Boolean =
        velocity > -FLING_DP * density &&
            (offset >= DISMISS_DP * density || (offset >= MIN_FLING_DP * density && velocity >= FLING_DP * density))

    fun recover(
        scope: kotlinx.coroutines.CoroutineScope,
        velocity: Float,
        reduced: Boolean,
    ) {
        recovery?.cancel()
        recovery =
            scope.launch {
                animate(offset, 0f, velocity, Motion.springOrSnap(Motion.Standard, reduced)) { value, _ ->
                    offset = value.coerceAtLeast(0f)
                }
            }
    }
}

@Composable
internal fun rememberSheetDrag(onDismiss: () -> Unit): SheetDrag {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val reduced = rememberReducedMotion()
    val dismiss by rememberUpdatedState(onDismiss)
    return remember(scope, density, reduced) {
        SheetDrag { velocity ->
            if (shouldDismiss(velocity, density)) dismiss() else recover(scope, velocity, reduced)
        }
    }
}

@Composable
internal fun Modifier.sheetHeader(drag: SheetDrag) =
    draggable(
        state = rememberDraggableState { drag.pull(it, 0, 0) },
        orientation = Orientation.Vertical,
        onDragStopped = { drag.release(it) },
    )

@Composable
internal fun Modifier.sheetList(
    drag: SheetDrag,
    list: LazyListState,
): Modifier =
    nestedScroll(
        remember(drag, list) {
            object : NestedScrollConnection {
                override fun onPreScroll(
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset =
                    if (source == NestedScrollSource.UserInput) {
                        Offset(
                            0f,
                            drag.pull(available.y, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset),
                        )
                    } else {
                        Offset.Zero
                    }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset = if (available.y > 0f) onPreScroll(available, source) else Offset.Zero

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (!drag.userDragging) return Velocity.Zero
                    drag.release(available.y)
                    return Velocity(0f, available.y)
                }
            }
        },
    )
