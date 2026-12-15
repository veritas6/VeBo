package com.weiboreopen.app

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.first

internal enum class TimelineVisibility {
    Exposed,
    Drawer,
    Covered,
}

internal val LocalTimelineVisibility = staticCompositionLocalOf { TimelineVisibility.Exposed }

/** Retain the restored key only across measured size changes, never across another reading action. */
internal class OrderLayoutRetention private constructor(
    private val anchor: OrderSwitchAnchor,
    private var previous: LazyListLayoutInfo,
) {
    suspend fun observe(
        list: LazyListState,
        ownsPosition: () -> Boolean,
    ) {
        snapshotFlow { list.layoutInfo to list.isScrollInProgress }
            .first { (_, scrolling) ->
                !ownsPosition() || scrolling || !adjust(list, list.layoutInfo, ownsPosition)
            }
    }

    private suspend fun adjust(
        list: LazyListState,
        layout: LazyListLayoutInfo,
        ownsPosition: () -> Boolean,
    ): Boolean {
        val item = layout.visibleItemsInfo.firstOrNull { it.key == "post:${anchor.statusId}" }
        if (item == null || !sameLayoutContext(layout, item.index)) return false
        val delta = layout.physicalTop(item) - anchor.physicalTop
        val kept = delta == 0 || correctOffset(list, layout, delta, ownsPosition)
        previous = list.layoutInfo
        return kept && anchoredAt(item.key)
    }

    private fun anchoredAt(key: Any): Boolean =
        previous.visibleItemsInfo.any { it.key == key && previous.physicalTop(it) == anchor.physicalTop }

    private suspend fun correctOffset(
        list: LazyListState,
        layout: LazyListLayoutInfo,
        delta: Int,
        ownsPosition: () -> Boolean,
    ): Boolean {
        if (!layoutDisplacedItems(layout, delta) || !ownsPosition() || list.isScrollInProgress) return false
        val requested = if (layout.reverseLayout) -delta else delta
        return list.scrollBy(requested.toFloat()) == requested.toFloat() && ownsPosition()
    }

    private fun sameLayoutContext(
        layout: LazyListLayoutInfo,
        index: Int,
    ): Boolean =
        layout.reverseLayout == previous.reverseLayout &&
            layout.viewportSize == previous.viewportSize &&
            layout.beforeContentPadding == previous.beforeContentPadding &&
            layout.afterContentPadding == previous.afterContentPadding &&
            layout.totalItemsCount == previous.totalItemsCount &&
            previous.visibleItemsInfo.any { it.key == "post:${anchor.statusId}" && it.index == index }

    private fun sizesChanged(layout: LazyListLayoutInfo): Boolean =
        layout.visibleItemsInfo.any { current ->
            previous.visibleItemsInfo.any {
                it.key == current.key && it.index == current.index && it.size != current.size
            }
        }

    private fun layoutDisplacedItems(
        layout: LazyListLayoutInfo,
        delta: Int,
    ): Boolean =
        sizesChanged(layout) ||
            previous.visibleItemsInfo.any { old ->
                // A resized boundary item can leave the measured set in the layout that moves the anchor.
                val shiftedTop = previous.physicalTop(old) + delta
                val outside = shiftedTop >= layout.viewportSize.height || shiftedTop + old.size <= 0
                outside && layout.visibleItemsInfo.none { it.key == old.key }
            }

    companion object {
        fun start(
            list: LazyListState,
            anchor: OrderSwitchAnchor,
        ): OrderLayoutRetention? {
            val layout = list.layoutInfo
            val item = layout.visibleItemsInfo.firstOrNull { it.key == "post:${anchor.statusId}" }
            return if (item != null && layout.physicalTop(item) == anchor.physicalTop) {
                OrderLayoutRetention(anchor, layout)
            } else {
                null
            }
        }
    }
}
