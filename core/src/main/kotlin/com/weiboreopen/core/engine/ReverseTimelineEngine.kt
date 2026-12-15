package com.weiboreopen.core.engine

import androidx.compose.runtime.Immutable
import com.weiboreopen.core.Status

@Immutable
enum class FeedSortOrder { NewestFirst, OldestFirst }

@Immutable
data class FeedReadAnchor(
    val feedKey: String,
    val anchorStatusId: String,
    val anchorOffsetPx: Int,
    val updatedAtMs: Long,
)

@Immutable
data class TimelineGap(
    val gapId: String,
    val feedKey: String,
    val upperStatusId: String,
    val lowerStatusId: String,
    val isLoading: Boolean = false,
    val nextCursor: String? = null,
)

@Immutable
sealed interface TimelineEntry {
    @Immutable
    data class Post(
        val status: Status,
    ) : TimelineEntry

    @Immutable
    data class Gap(
        val gap: TimelineGap,
    ) : TimelineEntry
}

@Immutable
data class ReverseTimelineState(
    val posts: List<Status> = emptyList(),
    val gaps: List<TimelineGap> = emptyList(),
    val nextCursor: String? = null,
)

/** A feed-scoped reducer. Callers own caching, sort preference, and page requests. */
class ReverseTimelineEngine(
    private val feedKey: String,
) {
    fun mergeRefreshPage(
        existingPosts: List<Status>,
        existingGaps: List<TimelineGap>,
        incomingPage: List<Status>,
        incomingNextCursor: String?,
    ): ReverseTimelineState {
        val cached = sortedPosts(existingPosts)
        val incoming = sortedPosts(incomingPage)
        val newestCached = cached.firstOrNull()?.id
        val oldestIncoming = incoming.lastOrNull()?.id
        val newestIncoming = incoming.firstOrNull()?.id
        val gaps =
            if (oldestIncoming != null && newestIncoming != null) {
                existingGaps.mapNotNull { it.reconcileRefresh(newestIncoming, oldestIncoming, incomingNextCursor) }
            } else {
                existingGaps
            }
        // When every incoming ID is newer, the page cannot overlap the cache.
        val newGap =
            if (oldestIncoming != null && newestCached != null && compareIds(oldestIncoming, newestCached) > 0) {
                TimelineGap(
                    "$feedKey:$oldestIncoming:$newestCached",
                    feedKey,
                    oldestIncoming,
                    newestCached,
                    nextCursor = incomingNextCursor ?: oldestIncoming,
                )
            } else {
                null
            }
        return ReverseTimelineState(sortedPosts(incoming + cached), gaps + listOfNotNull(newGap), incomingNextCursor)
    }

    /** When using state as input, the main feed cursor survives gap filling. */
    fun mergeGapFillPage(
        state: ReverseTimelineState,
        gapId: String,
        filledPage: List<Status>,
        nextCursor: String?,
    ): ReverseTimelineState =
        mergeGapFillPage(state.posts, state.gaps, gapId, filledPage, nextCursor).copy(nextCursor = state.nextCursor)

    /** The list-based overload returns the cursor supplied by the gap response. */
    fun mergeGapFillPage(
        existingPosts: List<Status>,
        existingGaps: List<TimelineGap>,
        gapId: String,
        filledPage: List<Status>,
        nextCursor: String?,
    ): ReverseTimelineState {
        val target = existingGaps.firstOrNull { it.feedKey == feedKey && it.gapId == gapId }
        val filled = sortedPosts(filledPage)
        val posts = if (target != null) sortedPosts(filled + existingPosts) else sortedPosts(existingPosts)
        val oldest = filled.lastOrNull()?.id
        val gaps = existingGaps.mapNotNull { if (it == target) it.afterFill(oldest, nextCursor) else it }
        return ReverseTimelineState(posts, gaps, nextCursor)
    }

    fun buildDisplayList(
        posts: List<Status>,
        gaps: List<TimelineGap>,
        sortOrder: FeedSortOrder,
    ): List<TimelineEntry> {
        val entries =
            sortedPosts(posts).map(TimelineEntry::Post) +
                gaps.filter { it.feedKey == feedKey }.map(TimelineEntry::Gap)
        return entries.sortedWith { left, right ->
            val order = compareIds(left.boundary(sortOrder), right.boundary(sortOrder))
            if (order == 0) {
                // A gap comes immediately after its boundary even if the direction is reversed.
                (left is TimelineEntry.Gap).compareTo(right is TimelineEntry.Gap)
            } else if (sortOrder == FeedSortOrder.NewestFirst) {
                -order
            } else {
                order
            }
        }
    }

    /** The caller can restore [FeedReadAnchor.anchorOffsetPx] at the returned list index. */
    fun resolveAnchorIndex(
        displayList: List<TimelineEntry>,
        anchor: FeedReadAnchor,
    ): Int? {
        if (anchor.feedKey != feedKey) return null
        return displayList
            .indexOfFirst { it is TimelineEntry.Post && compareIds(it.status.id, anchor.anchorStatusId) == 0 }
            .takeIf { it >= 0 }
    }

    private fun TimelineGap.reconcileRefresh(
        newest: String,
        oldest: String,
        cursorAfterRefresh: String?,
    ): TimelineGap? =
        when {
            feedKey != this@ReverseTimelineEngine.feedKey -> this
            compareIds(newest, upperStatusId) < 0 || compareIds(oldest, upperStatusId) >= 0 -> this
            compareIds(oldest, lowerStatusId) <= 0 -> null
            else -> copy(upperStatusId = oldest, nextCursor = cursorAfterRefresh ?: oldest)
        }
}

private fun TimelineGap.afterFill(
    oldest: String?,
    responseCursor: String?,
): TimelineGap? =
    when {
        oldest == null || responseCursor == null || compareIds(oldest, lowerStatusId) <= 0 -> null
        compareIds(oldest, upperStatusId) < 0 ->
            copy(upperStatusId = oldest, isLoading = false, nextCursor = responseCursor)
        responseCursor == nextCursor -> null
        else -> copy(isLoading = false, nextCursor = responseCursor)
    }

private fun TimelineEntry.boundary(order: FeedSortOrder): String =
    when (this) {
        is TimelineEntry.Post -> status.id
        is TimelineEntry.Gap -> if (order == FeedSortOrder.NewestFirst) gap.upperStatusId else gap.lowerStatusId
    }

private fun sortedPosts(posts: List<Status>): List<Status> =
    posts
        .distinctBy { it.id.toLongOrNull()?.toString() ?: it.id }
        .sortedWith { left, right -> compareIds(right.id, left.id) }

fun compareStatusIds(
    left: String,
    right: String,
): Int = compareIds(left, right)

// A separate lexical bucket keeps mixed numeric and legacy IDs transitive.
internal fun compareIds(
    left: String,
    right: String,
): Int {
    val first = left.toLongOrNull()
    val second = right.toLongOrNull()
    return when {
        first != null && second != null -> first.compareTo(second)
        first != null -> 1
        second != null -> -1
        else -> left.compareTo(right)
    }
}
