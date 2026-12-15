package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class FixtureStartupRefresh(
    private val emit: (String) -> Unit,
) {
    private var stage: String? = null
    private var rejected = false

    @Synchronized
    fun configure(kind: String?) {
        stage = kind?.takeIf { it in setOf("start-refresh-seed", "start-refresh-new", "start-refresh-reject") }
        rejected = false
    }

    @Synchronized
    fun read(
        path: String,
        query: String,
    ): Result? {
        val active = stage
        val params = parameters(query)
        return if (active == null || path != "/ajax/$FRIENDS_TIMELINE" || !params["list_id"].isNullOrBlank()) {
            null
        } else {
            reply(active, params["max_id"]?.takeUnless(String::isBlank))
        }
    }

    private fun reply(
        active: String,
        cursor: String?,
    ): Result {
        if (cursor == null && active == "start-refresh-reject" && !rejected) {
            rejected = true
            emit("startup_refresh cursor=first result=reject")
            return Result(null)
        }
        val ids =
            when {
                cursor != null -> BASE downTo BASE - OLDER_COUNT + 1
                active == "start-refresh-seed" -> BASE + PAGE_SIZE downTo BASE + 1
                else -> BASE + PAGE_SIZE + 1 downTo BASE + 1
            }
        emit("startup_refresh cursor=${cursor ?: "first"} result=ok newest=${ids.first}")
        return Result(page(ids, if (cursor == null) (BASE + 1).toString() else "0"))
    }

    private fun page(
        ids: IntProgression,
        cursor: String,
    ): JsonObject =
        fixtureSuccess(
            JsonObject(
                mapOf(
                    "statuses" to JsonArray(ids.map(::post)),
                    "max_id" to JsonPrimitive(cursor),
                ),
            ),
        )

    private fun post(id: Int): JsonObject =
        JsonObject(
            mapOf(
                "id" to JsonPrimitive(id),
                "text_raw" to JsonPrimitive("启动刷新样本第 $id 条"),
                "created_at" to JsonPrimitive("Mon Nov 23 09:20:00 +0800 2026"),
                "user" to JsonObject(mapOf("id" to JsonPrimitive(AUTHOR_ID), "screen_name" to JsonPrimitive("离线启动笔记"))),
            ),
        )

    data class Result(
        val payload: JsonObject?,
    )

    private companion object {
        const val BASE = 9600
        const val PAGE_SIZE = 10
        const val OLDER_COUNT = 3
        const val AUTHOR_ID = 6005
    }
}
