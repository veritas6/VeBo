package com.weiboreopen.app

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

private val DockScrollThreshold = 28.dp

/** scrollToItem forces remeasurement; an oversized offset can move the requested card beyond the viewport. */
internal suspend fun LazyListState.awaitMeasuredTarget(
    index: Int,
    statusId: String,
    offset: Int = 0,
): LazyListLayoutInfo =
    snapshotFlow { layoutInfo }.first { layout ->
        val visible = layout.visibleItemsInfo
        val resolved = visible.any { it.key == "post:$statusId" || it.index == index }
        val clamped = index !in 0 until layout.totalItemsCount || !canScrollForward || !canScrollBackward
        val passedTarget =
            (offset > 0 && firstVisibleItemIndex > index) ||
                (offset < 0 && visible.lastOrNull()?.index?.let { it < index } == true)
        visible.isNotEmpty() && (resolved || clamped || passedTarget)
    }

@Composable
internal fun Modifier.timelineScroll(
    list: LazyListState,
    onUserScroll: () -> Unit,
): Modifier {
    val app = LocalAppWorkspace.current
    val userScroll by rememberUpdatedState(onUserScroll)
    val density = LocalDensity.current
    val threshold = with(density) { DockScrollThreshold.toPx() }
    val dock = remember(list, threshold) { DockScrollHysteresis(threshold) }
    val connection =
        remember(list, dock) {
            FeedScrollConnection(list, dock, { app.dockVisible = it }) { userScroll() }
        }
    LaunchedEffect(list, dock) {
        snapshotFlow { list.atEitherEdge() }.collect { edge ->
            if (edge) app.dockVisible = dock.scroll(0f, true)
        }
    }
    DisposableEffect(list) { onDispose { app.dockVisible = true } }
    return nestedScroll(connection)
}

private fun LazyListState.atEitherEdge(): Boolean = !canScrollBackward || !canScrollForward

@Composable
internal fun rememberTimelineImageMotion(list: LazyListState): TimelineImageMotion {
    val scope = rememberCoroutineScope()
    return remember(list, scope) { TimelineImageMotion(list, scope) }
}

internal class TimelineImageMotion(
    list: LazyListState,
    private val scope: CoroutineScope,
) : NestedScrollConnection {
    private var touchDown = false
    private var awaitingFling by mutableStateOf(false)
    private var activeFlings by mutableStateOf(0)

    val isMoving: () -> Boolean = { list.isScrollInProgress || awaitingFling || activeFlings > 0 }

    fun observe(modifier: Modifier): Modifier =
        modifier.nestedScroll(this).pointerInput(this) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touchDown = down.type == PointerType.Touch || down.type == PointerType.Stylus
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                    } while (event.changes.any { it.pressed })
                } finally {
                    touchDown = false
                }
            }
        }

    override fun onPreScroll(
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        // Keep the drag active while Compose hands it from the list to nested pre-fling.
        if (touchDown && source == NestedScrollSource.UserInput && available.y != 0f) awaitingFling = true
        return Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        val fling = currentCoroutineContext().job
        activeFlings++
        awaitingFling = false
        scope.launch {
            // The scroll coroutine can be cancelled by the next drag before post-fling runs.
            try {
                fling.join()
            } finally {
                activeFlings--
            }
        }
        return Velocity.Zero
    }
}

private class FeedScrollConnection(
    private val list: LazyListState,
    private val dock: DockScrollHysteresis,
    private val onDock: (Boolean) -> Unit,
    private val onUserScroll: () -> Unit,
) : NestedScrollConnection {
    override fun onPreScroll(
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (source == NestedScrollSource.UserInput && available.y != 0f) onUserScroll()
        return Offset.Zero
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        onDock(dock.scroll(consumed.y, list.atEitherEdge()))
        return Offset.Zero
    }
}
