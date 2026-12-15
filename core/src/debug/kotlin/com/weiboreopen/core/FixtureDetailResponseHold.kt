package com.weiboreopen.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

internal class FixtureDetailResponseHold(
    private val emit: (String) -> Unit,
) {
    private enum class Target(
        val label: String,
    ) {
        Reposts("repost"),
        HotComments("comment"),
        LatestComments("comment"),
        NotificationStatus("notification_status"),
        NotificationFirstPage("notification_first"),
        AuthorSearch("author_search"),
        Favorites("favorites"),
    }

    private val armed = AtomicReference<Target?>(null)
    private val active = AtomicReference<CompletableDeferred<Unit>?>(null)

    fun configure(kind: String?) {
        armed.set(
            when (kind) {
                "detail-reposts-2-held" -> Target.Reposts
                "detail-comments-hot-2-held" -> Target.HotComments
                "detail-comments-latest-2-held" -> Target.LatestComments
                "notifications-target-held" -> Target.NotificationStatus
                "notifications-author-return-held" -> Target.NotificationFirstPage
                "profile-search-2-held" -> Target.AuthorSearch
                "favorites-2-held" -> Target.Favorites
                else -> null
            },
        )
        active.getAndSet(null)?.cancel()
    }

    suspend fun awaitResponse(
        path: String,
        query: String,
    ): Boolean {
        val target = armed.get() ?: return true
        val params = parameters(query)
        val targetIdMatches =
            when (target) {
                Target.NotificationFirstPage, Target.AuthorSearch, Target.Favorites -> true
                else -> params["id"] == "1005"
            }
        val matching = targetIdMatches && matches(target, path, params)
        return if (matching && armed.compareAndSet(target, null)) holdResponse(target) else true
    }

    private suspend fun holdResponse(target: Target): Boolean {
        val release = CompletableDeferred<Unit>()
        active.set(release)
        emit("${target.label}_retry_hold=started")
        val completed =
            try {
                withTimeoutOrNull(HOLD_TIMEOUT_MS) {
                    release.await()
                    true
                } == true
            } finally {
                active.compareAndSet(release, null)
            }
        val phase = if (completed) "released" else "timeout"
        emit("${target.label}_retry_hold=$phase")
        return completed
    }

    private fun matches(
        target: Target,
        path: String,
        params: Map<String, String>,
    ): Boolean =
        when (target) {
            Target.Reposts -> path == "/ajax/statuses/repostTimeline" && params.page() == 2
            Target.NotificationStatus -> path == "/ajax/statuses/show"
            Target.NotificationFirstPage -> path == "/ajax/comments/to_me" && params["max_id"] == null
            Target.AuthorSearch -> isAuthorSearchPageTwo(path, params)
            Target.Favorites -> path == "/ajax/favorites/all_fav" && params.page() == 2
            Target.HotComments, Target.LatestComments -> isCommentPageTwo(target, path, params)
        }

    private fun isCommentPageTwo(
        target: Target,
        path: String,
        params: Map<String, String>,
    ): Boolean {
        val rootComment = path == "/ajax/statuses/buildComments" && params["fetch_level"] == "0"
        val hot = target == Target.HotComments
        return rootComment &&
            params["flow"] == (if (hot) "0" else "1") &&
            params["max_id"] == (if (hot) "8520" else "8503")
    }

    private fun isAuthorSearchPageTwo(
        path: String,
        params: Map<String, String>,
    ): Boolean {
        val correctAuthor = params["q"] == "authorpagefixture" && params["uid"] == "6005"
        return path == "/ajax/profile/searchblog" && correctAuthor && params.page() == 2
    }

    fun release(): Boolean = active.get()?.complete(Unit) == true

    private companion object {
        const val HOLD_TIMEOUT_MS = 12_000L
    }
}
