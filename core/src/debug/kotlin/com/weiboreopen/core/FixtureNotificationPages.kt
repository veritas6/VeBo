package com.weiboreopen.core

import kotlinx.serialization.json.JsonElement
import java.util.concurrent.atomic.AtomicBoolean

internal class FixtureNotificationPages(
    private val emit: (String) -> Unit,
) {
    private enum class Category(
        val path: String,
        val label: String,
        val base: Int,
    ) {
        Comments("/ajax/comments/to_me", "评论", COMMENT_BASE),
        Mentions("/ajax/statuses/mentions", "提及", MENTION_BASE),
        Likes("/ajax/attitudes/to_me", "点赞", LIKE_BASE),
        ;

        val cursor get() = "opaque-$base-next"
        val selector get() = "notifications-${name.lowercase()}-2"
    }

    @Volatile
    private var mode: String? = null
    private val rejected = AtomicBoolean(false)

    fun configure(kind: String?) {
        mode = kind?.takeIf { it in EXTRA_MODES || Category.entries.any { category -> category.selector == it } }
        rejected.set(false)
    }

    data class Response(
        val payload: JsonElement?,
        val rejected: Boolean = false,
    )

    fun read(
        path: String,
        params: Map<String, String>,
    ): Response? {
        val selected = mode ?: return null
        val category = Category.entries.find { it.path == path }
        return when {
            category != null -> readPage(category, params["max_id"], selected)
            selected == "notification-source" -> sourceDetail(path, params)
            else -> null
        }
    }

    private fun readPage(
        category: Category,
        cursor: String?,
        selected: String,
    ): Response {
        val response =
            if (selected in AUTHOR_RETURN_MODES && cursor == null) {
                authorReturnRows(category)
            } else {
                page(category, cursor, selected)
            }
        val stage =
            when (cursor) {
                null -> "first"
                category.cursor -> "next"
                else -> "wrong"
            }
        emit("notification_page=${category.name} cursor=$stage rejected=${response.rejected}")
        return response
    }

    private fun page(
        category: Category,
        cursor: String?,
        selected: String,
    ): Response =
        when {
            cursor != null && cursor != category.cursor -> Response(null, true)
            selected == "notifications-empty" -> response("""{"ok":1,"data":{"list":[],"max_id":"0"}}""")
            selected == "notifications-unknown" -> response("""{"ok":1,"data":{"new_shape":[]}}""")
            hasMalformedRows(selected, category) ->
                response("""{"ok":1,"data":{"list":[${row(category, 1)},{}]}}""")
            selected == "notifications-duplicate" ->
                response(
                    """{"ok":1,"data":{"list":[${row(category, 1)},${row(category, 1)},${row(category, 2)}]}}""",
                )
            selected == "notification-source" -> response(SOURCE_ROWS)
            selected in TARGET_ENTRY_MODES -> response(TARGET_ENTRY_ROWS)
            selected == "notifications-target-control" -> response(TARGET_CONTROL_ROWS)
            cursor != null && selected == category.selector && rejected.compareAndSet(false, true) ->
                Response(null, true)
            else -> paginated(category, cursor == null)
        }

    private fun hasMalformedRows(
        selected: String,
        category: Category,
    ): Boolean =
        selected == "notifications-bad-row" ||
            (selected == "notifications-mixed" && category == Category.Comments)

    private fun paginated(
        category: Category,
        first: Boolean,
    ): Response {
        val indexes = if (first) listOf(1, 2) else listOf(SECOND_PAGE_INDEX)
        val rows = indexes.joinToString(",") { row(category, it) }
        val next = if (first) category.cursor else "0"
        return response("""{"ok":1,"data":{"list":[$rows],"max_id":"$next"}}""")
    }

    private fun row(
        category: Category,
        index: Int,
    ): String {
        val id = category.base + index
        val target = if (index == 2) CONTROL_STATUS else PRIMARY_STATUS
        return """{"id":$id,"user":{"id":$id,"screen_name":"离线通知用户$id"},
            "text_raw":"${category.label}分页样本$index","status_id":"$target"}"""
    }

    private fun authorReturnRows(category: Category): Response {
        val rows =
            (1..AUTHOR_RETURN_COUNT).joinToString(",") { index ->
                val actor = if (index % 2 == 0) OWN_AUTHOR else OTHER_AUTHOR
                val text = if (index == AUTHOR_RETURN_COUNT) "查询排除对照" else "回返定位样本$index"
                """{"id":${category.base + index},"user":{"id":$actor,"screen_name":"回返作者$index"},
                    "text_raw":"$text","status_id":"1005"}"""
            }
        return response("""{"ok":1,"data":{"list":[$rows],"max_id":"0"}}""")
    }

    private fun sourceDetail(
        path: String,
        params: Map<String, String>,
    ): Response? =
        when {
            path == "/ajax/statuses/show" && params["id"] == "8901" -> response(status("8901", "text"))
            path == "/ajax/statuses/show" && params["id"] == "8902" -> response(status("8902", "text_raw"))
            path == "/ajax/statuses/editHistory" && params["mid"] == "8901" -> response(REVISIONS)
            else -> null
        }

    private fun status(
        id: String,
        bodyField: String,
    ): String =
        """{"ok":1,"data":{"id":$id,"user":{"id":6005,"screen_name":"离线通知原博"},
            "$bodyField":"$RAW","created_at":"Mon Nov 23 09:20:00 +0800 2026","edit_count":2}}"""

    private fun response(body: String): Response = Response(WeiboJson.parseToJsonElement(body))

    private companion object {
        const val COMMENT_BASE = 9000
        const val MENTION_BASE = 9100
        const val LIKE_BASE = 9200
        const val SECOND_PAGE_INDEX = 3
        const val CONTROL_STATUS = 1004
        const val PRIMARY_STATUS = 1005
        const val AUTHOR_RETURN_COUNT = 16
        const val OWN_AUTHOR = 6005
        const val OTHER_AUTHOR = 6004

        val TARGET_ENTRY_MODES = setOf("notifications-target-entry", "notifications-target-held")
        val AUTHOR_RETURN_MODES = setOf("notifications-author-return", "notifications-author-return-held")
        val EXTRA_MODES =
            setOf(
                "notifications-empty",
                "notifications-unknown",
                "notifications-bad-row",
                "notifications-mixed",
                "notifications-duplicate",
                "notification-source",
                "notifications-target-entry",
                "notifications-target-held",
                "notifications-target-control",
                "notifications-author-return",
                "notifications-author-return-held",
            )
        const val RAW = "A<br>B &amp; C"
        const val TARGET_ENTRY_ROWS =
            """{"ok":1,"data":{"list":[
                {"id":9001,"user":{"id":6005,"screen_name":"通知作者甲"},"text_raw":"无摘要通知甲","status_id":"1005"},
                {"id":9002,"user":{"id":6004,"screen_name":"通知作者乙"},"text_raw":"空摘要通知乙",
                "status":{"id":1004,"text_raw":"   "}}],"max_id":"0"}}"""
        const val TARGET_CONTROL_ROWS =
            """{"ok":1,"data":{"list":[
                {"id":9001,"user":{"id":6005,"screen_name":"通知作者甲"},"text_raw":"有摘要通知甲",
                "status":{"id":1005,"text_raw":"独立原博摘要甲"}},
                {"id":9002,"user":{"id":6004,"screen_name":"通知作者乙"},"text_raw":"无目标通知乙"},
                {"id":9003,"user":{"id":6003,"screen_name":"通知作者丙"},"text_raw":"空目标通知丙",
                "status_id":"   "}],"max_id":"0"}}"""

        val SOURCE_ROWS =
            """{"ok":1,"data":{"list":[
                {"id":9001,"user":{"id":6005,"screen_name":"通知甲"},"text_raw":"$RAW",
                "status":{"id":8901,"text":"$RAW"}},
                {"id":9002,"user":{"id":6004,"screen_name":"通知乙"},"text":"$RAW",
                "status":{"id":8902,"text_raw":"$RAW"}},
                {"id":9003,"user":{"id":6003,"screen_name":"通知丙"},"text":"$RAW",
                "status":{"id":8901,"text":"$RAW"}}],"max_id":"0"}}"""
        val REVISIONS =
            """{"ok":1,"statuses":[
                {"version":1,"text":"$RAW","created_at":"Mon Nov 23 09:20:00 +0800 2026"},
                {"version":2,"text_raw":"$RAW","created_at":"Mon Nov 23 09:21:00 +0800 2026"}],"total":2}"""
    }
}
