package com.weiboreopen.app.ui.detail

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow

private data class DetailViewport(
    val height: Int,
    val count: Int,
    val atEnd: Boolean,
    val moving: Boolean,
)

/** Follow a shrinking viewport only when the reader was already at its end before the IME moved. */
@Composable
internal fun RetainDetailTailOnResize(list: LazyListState) {
    LaunchedEffect(list) {
        var previous: DetailViewport? = null
        snapshotFlow {
            val layout = list.layoutInfo
            DetailViewport(
                height = layout.viewportSize.height,
                count = layout.totalItemsCount,
                atEnd = !list.canScrollForward && list.canScrollBackward,
                moving = list.isScrollInProgress,
            )
        }.collect { current ->
            val before = previous
            val shrink = before != null && current.height in 1 until before.height && current.count == before.count
            val follow = shrink && before?.atEnd == true && !current.moving && !before.moving
            if (follow) list.requestScrollToItem(current.count - 1)
            previous = if (follow) current.copy(atEnd = true) else current
        }
    }
}
