package com.weiboreopen.app

import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.TimelineEntry

internal const val FEED_DOUBLE_TAP_MS = 400L

/** An event, not a saved preference; changing tabs never emits one. */
internal data class FeedRetap(
    val sequence: Int = 0,
    val refresh: Boolean = false,
)

internal class FeedRetapTracker {
    private var lastTap: Long? = null
    private var sequence = 0

    fun tap(now: Long): FeedRetap {
        val double = lastTap?.let { now - it in 0..FEED_DOUBLE_TAP_MS } == true
        lastTap = if (double) null else now
        return FeedRetap(++sequence, double)
    }

    fun reset() {
        lastTap = null
    }
}

/** Only actual user scroll consumption affects the dock. Both list ends always show it. */
internal class DockScrollHysteresis(
    private val threshold: Float,
) {
    private var distance = 0f
    var visible = true
        private set

    fun scroll(
        delta: Float,
        atEdge: Boolean,
    ): Boolean {
        if (atEdge) {
            distance = 0f
            visible = true
        } else if (delta != 0f) {
            if (distance * delta < 0) distance = 0f
            distance += delta
            if (distance <= -threshold) {
                visible = false
                distance = 0f
            } else if (distance >= threshold) {
                visible = true
                distance = 0f
            }
        }
        return visible
    }
}

internal fun visibleAnchorIndex(
    layoutEntries: List<TimelineEntry>,
    statusId: String,
    order: FeedSortOrder,
): Int? =
    layoutEntries
        .indexOfFirst { it is TimelineEntry.Post && it.status.id == statusId }
        .takeIf { it >= 0 }
        ?.let { it + if (order == FeedSortOrder.OldestFirst) 1 else 0 }
