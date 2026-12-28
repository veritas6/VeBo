package com.weiboreopen.core

import com.weiboreopen.core.engine.canonicalStatusId
import com.weiboreopen.core.engine.compareIds
import com.weiboreopen.core.engine.sortedPosts
import kotlinx.coroutines.delay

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
        private var pageLimitReached = false

        fun append(page: FeedPage): Boolean {
            requested.add(cursor)
            for (post in sortedPosts(page.posts)) {
                val id = canonicalStatusId(post.id)
                if (id !in existing && id !in posts) {
                    if (added == maxPosts) {
                        // Replay the split page on the next tap. Its opaque next cursor would skip the suffix.
                        cursor = cursor ?: posts.values.last().id
                        return false
                    }
                    added++
                }
                posts.putIfAbsent(id, post)
            }
            val reached = page.posts.any { compareIds(it.id, boundary) <= 0 }
            cursor = page.nextCursor?.takeUnless { it in requested }
            if (!reached && added == maxPosts && cursor == null) cursor = posts.values.last().id
            val hasMore = !reached && added < maxPosts && cursor != null
            pageLimitReached = hasMore && requested.size >= maxPages
            return hasMore && !pageLimitReached
        }

        fun result(failure: WeiboResult.Failure?): WeiboResult<FeedPage> {
            val interruption = if (pageLimitReached) unrecognizedResponse() else failure
            // An empty partial batch has no boundary to merge. Keep any existing gap intact.
            if (interruption != null && posts.isEmpty()) return interruption
            return WeiboResult.Success(FeedPage(posts.values.toList(), cursor, continuationFailure = interruption))
        }
    }
}
