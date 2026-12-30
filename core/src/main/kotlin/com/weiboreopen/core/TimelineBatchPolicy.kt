package com.weiboreopen.core

import com.weiboreopen.core.engine.canonicalStatusId
import com.weiboreopen.core.engine.compareIds
import com.weiboreopen.core.engine.sortedPosts
import kotlinx.coroutines.delay

/** Compare numeric IDs canonically, but keep the original wire spelling for replay. */
internal fun String.cursorKey(): String = if (all { it in '0'..'9' }) trimStart('0').ifEmpty { "0" } else this

private enum class BatchStop { ReachedBoundary, Exhausted, DuplicateCursor, TruncatedAtMaxPosts, PageLimitReached }

/** Accumulate outside Room. The caller holds the feed request lock through the single final write. */
internal class TimelineBatchPolicy(
    private val maxPosts: Int = 500,
    private val maxPages: Int = 40,
    private val paceMs: Long = 250L,
) {
    init {
        require(maxPosts > 0 && maxPages > 0 && paceMs >= 0)
    }

    suspend fun collect(
        cached: List<Status>,
        boundary: String,
        startCursor: String?,
        first: WeiboResult<FeedPage>,
        fetch: suspend (String) -> WeiboResult<FeedPage>,
    ): WeiboResult<FeedPage> {
        if (first is WeiboResult.Failure) return first
        val batch = Batch(cached, boundary, startCursor)
        var response = first
        while (response is WeiboResult.Success && batch.append(response.value)) {
            delay(paceMs)
            response = fetch(requireNotNull(batch.cursor))
        }
        return batch.result(response as? WeiboResult.Failure)
    }

    private inner class Batch(
        cached: List<Status>,
        val boundary: String,
        var cursor: String?,
    ) {
        private val existing = cached.mapTo(HashSet()) { canonicalStatusId(it.id) }
        private val posts = linkedMapOf<String, Status>()
        private val requested = mutableSetOf<String?>()
        private var added = 0
        private var stop: BatchStop? = null

        fun append(page: FeedPage): Boolean {
            requested.add(cursor.normalizedCursor()?.cursorKey())
            for (post in sortedPosts(page.posts)) {
                val id = canonicalStatusId(post.id)
                if (id !in existing && id !in posts) {
                    if (added == maxPosts) {
                        // Replay the split page on the next tap. Its opaque next cursor would skip the suffix.
                        cursor = cursor ?: posts.values.last().id
                        stop = BatchStop.TruncatedAtMaxPosts
                        return false
                    }
                    added++
                }
                posts.putIfAbsent(id, post)
            }
            val next = page.nextCursor.normalizedCursor()
            val duplicate = next != null && next.cursorKey() in requested
            cursor = next.takeUnless { duplicate }
            stop =
                when {
                    page.posts.any { compareIds(it.id, boundary) <= 0 } -> BatchStop.ReachedBoundary
                    next == null -> BatchStop.Exhausted
                    duplicate -> BatchStop.DuplicateCursor
                    added == maxPosts -> BatchStop.TruncatedAtMaxPosts
                    requested.size >= maxPages -> BatchStop.PageLimitReached
                    else -> null
                }
            return stop == null
        }

        fun result(failure: WeiboResult.Failure?): WeiboResult<FeedPage> {
            val interruption = if (stop == BatchStop.PageLimitReached) unrecognizedResponse() else failure
            // An empty partial batch has no boundary to merge. Keep any existing gap intact.
            if (interruption != null && posts.isEmpty()) return interruption
            return WeiboResult.Success(FeedPage(posts.values.toList(), cursor, continuationFailure = interruption))
        }
    }
}
