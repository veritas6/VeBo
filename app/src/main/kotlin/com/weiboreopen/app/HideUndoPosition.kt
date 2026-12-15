package com.weiboreopen.app

import androidx.compose.foundation.lazy.LazyListState
import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.TimelineEntry

/** A hide owns its original list position until the reader starts another reading action. */
internal class HideUndoPosition {
    private data class Capture(
        val hiddenId: String,
        val firstId: String,
        val offset: Int,
    )

    var list: LazyListState? = null
    private var capture: Capture? = null
    private var undoRequested = false

    fun capture(postId: String) {
        clear()
        val state = list ?: return
        val items = state.layoutInfo.visibleItemsInfo
        if (items.none { it.key == "post:$postId" }) return
        val key = items.firstOrNull { it.index == state.firstVisibleItemIndex }?.key as? String
        if (key != null && key.startsWith("post:")) {
            capture = Capture(postId, key.removePrefix("post:"), state.firstVisibleItemScrollOffset)
        }
    }

    fun undo(postId: String) {
        undoRequested = capture?.hiddenId == postId
    }

    fun restore(
        entries: List<TimelineEntry>,
        order: FeedSortOrder,
    ) {
        val saved = capture?.takeIf { undoRequested } ?: return
        val state = list ?: return
        if (visibleAnchorIndex(entries, saved.hiddenId, order) != null) {
            val index = visibleAnchorIndex(entries, saved.firstId, order)
            clear()
            if (index != null) state.requestScrollToItem(index, saved.offset)
        }
    }

    fun clear() {
        capture = null
        undoRequested = false
    }
}

/** Keeps the oldest visible post fixed when reverse-mode pagination prepends older rows below it. */
internal class ReverseOlderLoadAnchor {
    private data class Capture(
        val postId: String,
        val previousIndex: Int,
        val scrollOffset: Int,
    )

    private var capture: Capture? = null

    fun sync(
        list: LazyListState,
        entries: List<TimelineEntry>,
        order: FeedSortOrder,
        loadingMore: Boolean,
    ) {
        if (order != FeedSortOrder.OldestFirst) {
            capture = null
            return
        }
        val saved = capture
        if (saved != null) {
            val currentIndex = visibleAnchorIndex(entries, saved.postId, order)
            if (currentIndex != null && currentIndex > saved.previousIndex) {
                capture = null
                list.requestScrollToItem(currentIndex, saved.scrollOffset)
                return
            }
        }
        if (loadingMore) {
            capture(list)
        } else if (saved != null && list.firstVisibleItemIndex != 0) {
            capture = null
        }
    }

    fun capture(list: LazyListState) {
        val layout = list.layoutInfo
        if (!layout.reverseLayout || list.firstVisibleItemIndex != 0) {
            capture = null
            return
        }
        val post =
            layout.visibleItemsInfo
                .filter { it.key.toString().startsWith("post:") }
                .minByOrNull { it.index }
        capture =
            post?.let {
                Capture(
                    postId = it.key.toString().removePrefix("post:"),
                    previousIndex = it.index,
                    scrollOffset = -it.offset,
                )
            }
    }

    fun clear() {
        capture = null
    }
}
