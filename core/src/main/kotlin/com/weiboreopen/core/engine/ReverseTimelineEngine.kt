package com.weiboreopen.core.engine

import androidx.compose.runtime.Immutable
import com.weiboreopen.core.Status

@Immutable
enum class FeedSortOrder { NewestFirst, OldestFirst }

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
data class FeedReadAnchor(
    val feedKey: String,
    val anchorStatusId: String,
    val anchorOffsetPx: Int,
    val updatedAtMs: Long,
)

@Immutable
sealed interface TimelineEntry {
    val key: String

    @Immutable
    data class Post(
        val status: Status,
    ) : TimelineEntry {
        override val key: String = "post:${status.id}"
    }

    @Immutable
    data class Gap(
        val gap: TimelineGap,
    ) : TimelineEntry {
        override val key: String = "gap:${gap.gapId}"
    }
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
        // An exhausted or stalled cursor cannot offer a useful continuation.
        val resumable = oldestIncoming?.takeIf { incomingNextCursor != null }
        val newGap =
            if (resumable != null && newestCached != null && compareIds(resumable, newestCached) > 0) {
                TimelineGap(
                    "$feedKey:$resumable:$newestCached",
                    feedKey,
                    resumable,
                    newestCached,
                    nextCursor = incomingNextCursor,
                )
            } else {
                null
            }
        return ReverseTimelineState(
            mergeSortedDescending(incoming, cached),
            gaps + listOfNotNull(newGap),
            incomingNextCursor,
        )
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
        val cached = sortedPosts(existingPosts)
        val posts = if (target != null) mergeSortedDescending(filled, cached) else cached
        val oldest = filled.lastOrNull()?.id
        val gaps = existingGaps.mapNotNull { if (it == target) it.afterFill(oldest, nextCursor) else it }
        return ReverseTimelineState(posts, gaps, nextCursor)
    }

    fun buildDisplayList(
        posts: List<Status>,
        gaps: List<TimelineGap>,
        sortOrder: FeedSortOrder,
    ): List<TimelineEntry> {
        val orderedPosts = sortedPosts(posts)
        val feedGaps = gaps.filter { it.feedKey == feedKey }
        if (feedGaps.isEmpty()) {
            val out = ArrayList<TimelineEntry>(orderedPosts.size)
            if (sortOrder == FeedSortOrder.NewestFirst) {
                for (post in orderedPosts) out.add(TimelineEntry.Post(post))
            } else {
                for (i in orderedPosts.lastIndex downTo 0) out.add(TimelineEntry.Post(orderedPosts[i]))
            }
            return out
        }
        val entries = ArrayList<TimelineEntry>(orderedPosts.size + feedGaps.size)
        for (post in orderedPosts) entries.add(TimelineEntry.Post(post))
        for (gap in feedGaps) entries.add(TimelineEntry.Gap(gap))
        entries.sortWith { left, right ->
            val order = compareIds(left.boundary(sortOrder), right.boundary(sortOrder))
            if (order == 0) {
                (left is TimelineEntry.Gap).compareTo(right is TimelineEntry.Gap)
            } else if (sortOrder == FeedSortOrder.NewestFirst) {
                -order
            } else {
                order
            }
        }
        return entries
    }

    /** The caller can restore [FeedReadAnchor.anchorOffsetPx] at the returned list index. */
    fun resolveAnchorIndex(
        displayList: List<TimelineEntry>,
        anchor: FeedReadAnchor,
    ): Int? {
        if (anchor.feedKey != feedKey) return null
        val targetLong = anchor.anchorStatusId.toLongOrNull()
        val index =
            displayList.indexOfFirst { entry ->
                entry is TimelineEntry.Post &&
                    (
                        entry.status.id == anchor.anchorStatusId ||
                            (targetLong != null && entry.status.id.toLongOrNull() == targetLong)
                    )
            }
        return index.takeIf { it >= 0 }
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

internal fun canonicalStatusId(id: String): String = id.toLongOrNull()?.toString() ?: id

private class KeyedStatus(
    val status: Status,
    val num: Long?,
)

private fun compareKeyedDesc(
    left: KeyedStatus,
    right: KeyedStatus,
): Int {
    val a = left.num
    val b = right.num
    return when {
        a != null && b != null -> b.compareTo(a)
        a != null -> -1
        b != null -> 1
        else -> right.status.id.compareTo(left.status.id)
    }
}

private fun isStrictlyDescending(posts: List<Status>): Boolean {
    if (posts.size <= 1) return true
    var prevId = posts[0].id
    var prevNum = prevId.toLongOrNull()
    var sorted = true
    var i = 1
    while (i < posts.size && sorted) {
        val curId = posts[i++].id
        val curNum = curId.toLongOrNull()
        val cmp =
            when {
                prevNum != null && curNum != null -> prevNum.compareTo(curNum)
                prevNum != null -> 1
                curNum != null -> -1
                else -> prevId.compareTo(curId)
            }
        if (cmp <= 0) sorted = false
        prevId = curId
        prevNum = curNum
    }
    return sorted
}

// Stable two-pointer merge of two strictly-descending lists; incoming wins on equal ID.
private fun mergeSortedDescending(
    incoming: List<Status>,
    cached: List<Status>,
): List<Status> =
    when {
        incoming.isEmpty() -> cached
        cached.isEmpty() -> incoming
        else -> {
            val out = ArrayList<Status>(incoming.size + cached.size)
            var i = 0
            var j = 0
            while (i < incoming.size && j < cached.size) {
                val a = incoming[i]
                val b = cached[j]
                val cmp = compareIds(a.id, b.id)
                when {
                    cmp > 0 -> {
                        out.add(a)
                        i++
                    }
                    cmp < 0 -> {
                        out.add(b)
                        j++
                    }
                    else -> {
                        out.add(a)
                        i++
                        j++
                    }
                }
            }
            while (i < incoming.size) out.add(incoming[i++])
            while (j < cached.size) out.add(cached[j++])
            out
        }
    }

internal fun sortedPosts(posts: List<Status>): List<Status> {
    if (posts.size <= 1 || isStrictlyDescending(posts)) return posts
    val seenLongs = HashSet<Long>(posts.size)
    val seenStrings = HashSet<String>()
    val keyed = ArrayList<KeyedStatus>(posts.size)
    for (post in posts) {
        val num = post.id.toLongOrNull()
        val added = if (num != null) seenLongs.add(num) else seenStrings.add(post.id)
        if (added) keyed.add(KeyedStatus(post, num))
    }
    keyed.sortWith(::compareKeyedDesc)
    val result = ArrayList<Status>(keyed.size)
    for (item in keyed) result.add(item.status)
    return result
}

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
