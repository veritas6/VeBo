package com.weiboreopen.core

import java.util.concurrent.atomic.AtomicBoolean

internal class FixtureDetailReadFaults(
    private val emit: (String) -> Unit,
) {
    @Volatile
    var enabled = false

    private enum class Tab(
        val path: String,
        val label: String,
    ) {
        Likes("/ajax/attitudes/show", "likes"),
        Reposts("/ajax/statuses/repostTimeline", "reposts"),
    }

    private data class Fault(
        val tab: Tab,
        val page: Int,
    )

    @Volatile
    private var fault: Fault? = null

    @Volatile
    private var commentOrder: CommentOrder? = null

    @Volatile
    private var firstCommentPage = false

    val commentPagination: Boolean get() = commentOrder != null

    private val armed = AtomicBoolean(false)

    fun configure(kind: String?) {
        fault =
            when (kind) {
                "detail-likes-1" -> Fault(Tab.Likes, 1)
                "detail-likes-2" -> Fault(Tab.Likes, 2)
                "detail-reposts-1" -> Fault(Tab.Reposts, 1)
                "detail-reposts-2", "detail-reposts-2-held" -> Fault(Tab.Reposts, 2)
                else -> null
            }
        commentOrder =
            when (kind) {
                "detail-comments-hot-1", "detail-comments-hot-2", "detail-comments-hot-2-held" -> CommentOrder.Hot
                "detail-comments-latest-2", "detail-comments-latest-2-held" -> CommentOrder.Latest
                else -> null
            }
        firstCommentPage = kind == "detail-comments-hot-1"
        armed.set(fault != null || commentOrder != null)
    }

    fun reject(
        method: String,
        path: String,
        query: String,
    ): Boolean {
        val tab = Tab.entries.firstOrNull { it.path == path }
        val target = fault
        val isEnabledRead = enabled && method == "GET"
        return when {
            !isEnabledRead -> false
            path == "/ajax/statuses/buildComments" -> rejectCommentPage(parameters(query))
            tab != null && target != null -> rejectPage(tab, target, parameters(query))
            else -> false
        }
    }

    private fun rejectCommentPage(params: Map<String, String>): Boolean {
        val target = commentOrder
        if (target == null || params["id"] != "1005" || params["fetch_level"] != "0") return false
        val order = CommentOrder.entries.firstOrNull { it.flow == params["flow"] }
        val cursor = params["max_id"]
        val expected =
            when {
                firstCommentPage -> null
                target == CommentOrder.Hot -> "8520"
                else -> "8503"
            }
        val rejected = order == target && cursor == expected && armed.compareAndSet(true, false)
        val cursorLabel =
            when (cursor) {
                null -> "first"
                "8520", "8503" -> cursor
                else -> "other"
            }
        emit("comment_page=${order?.name ?: "other"} cursor=$cursorLabel rejected=$rejected")
        return rejected
    }

    private fun rejectPage(
        tab: Tab,
        target: Fault,
        params: Map<String, String>,
    ): Boolean {
        if (params["id"] != "1005") return false
        val page = params.page()
        val rejected = tab == target.tab && page == target.page && armed.compareAndSet(true, false)
        emit("detail_page=${tab.label} page=$page rejected=$rejected")
        return rejected
    }
}
