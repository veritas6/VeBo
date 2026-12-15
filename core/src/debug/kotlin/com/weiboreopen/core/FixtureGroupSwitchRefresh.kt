package com.weiboreopen.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class FixtureGroupSwitchRefresh(
    private val emit: (String) -> Unit,
) {
    private val counts = mutableMapOf<String, Int>()
    private var armed: Pair<String, String>? = null
    private var active: CompletableDeferred<Unit>? = null

    @Volatile
    private var enabled = false

    @Synchronized
    fun configure(kind: String?) {
        enabled = kind == "group-switch-refresh"
        counts.clear()
        armed = null
        active?.cancel()
        active = null
    }

    @Synchronized
    fun control(
        path: String,
        query: String,
    ): Boolean {
        if (!enabled) return false
        val params = parameters(query)
        return when (path) {
            "/fixture/group-refresh/arm" -> {
                val group = params["group"]
                val mode = params["mode"]
                val busy = armed != null || active != null
                if (group !in groups || mode !in setOf("hold", "reject") || busy) {
                    false
                } else {
                    armed = requireNotNull(group) to requireNotNull(mode)
                    true
                }
            }
            "/fixture/group-refresh/release" -> active?.complete(Unit) == true
            else -> false
        }
    }

    suspend fun read(
        path: String,
        query: String,
    ): Result? {
        val params = parameters(query)
        val group = params["list_id"]
        val base = groups[group]
        return if (!enabled || path !in paths || base == null) {
            null
        } else {
            val cursor = params["max_id"]?.takeUnless(String::isBlank)
            respond(requireNotNull(group), prepare(group, base, cursor))
        }
    }

    private suspend fun respond(
        group: String,
        reply: Reply,
    ): Result {
        val gate = reply.gate ?: return Result(reply.payload)
        val completed =
            try {
                withTimeoutOrNull(HOLD_TIMEOUT_MS) {
                    gate.await()
                    true
                } == true
            } finally {
                synchronized(this) { if (active === gate) active = null }
            }
        emit("group_refresh group=$group hold=${if (completed) "released" else "timeout"}")
        return Result(reply.payload.takeIf { completed })
    }

    @Synchronized
    private fun prepare(
        group: String,
        base: Int,
        cursor: String?,
    ): Reply {
        val count = counts[group] ?: 0
        val mode = armed?.takeIf { it.first == group && cursor == null }?.second
        if (mode != null) armed = null
        emit("group_refresh group=$group cursor=${cursor ?: "first"} result=${mode ?: "ok"}")
        if (mode == "reject") return Reply(null)
        val payload =
            if (cursor == null) {
                counts[group] = count + 1
                page(group, (base + count + PAGE_SIZE downTo base + 1), (base + 1).toString())
            } else {
                page(group, (base downTo base - 2), "0")
            }
        val gate = if (mode == "hold") CompletableDeferred<Unit>().also { active = it } else null
        return Reply(payload, gate)
    }

    private fun page(
        group: String,
        ids: IntProgression,
        cursor: String,
    ): JsonObject =
        fixtureSuccess(
            JsonObject(
                mapOf(
                    "statuses" to JsonArray(ids.map { post(group, it) }),
                    "max_id" to JsonPrimitive(cursor),
                ),
            ),
        )

    private fun post(
        group: String,
        id: Int,
    ): JsonObject =
        JsonObject(
            mapOf(
                "id" to JsonPrimitive(id),
                "text_raw" to JsonPrimitive("切组试次 $group 第 $id 条"),
                "created_at" to JsonPrimitive("Mon Nov 23 09:20:00 +0800 2026"),
                "user" to JsonObject(mapOf("id" to JsonPrimitive(AUTHOR_ID), "screen_name" to JsonPrimitive("离线分组笔记"))),
            ),
        )

    data class Result(
        val payload: JsonObject?,
    )

    private data class Reply(
        val payload: JsonObject?,
        val gate: CompletableDeferred<Unit>? = null,
    )

    private companion object {
        const val HOLD_TIMEOUT_MS = 12_000L
        const val PAGE_SIZE = 10
        const val AUTHOR_ID = 6005
        val groups = mapOf("501" to 9300, "509" to 9400, "503" to 9500)
        val paths = setOf("/ajax/$FRIENDS_TIMELINE", "/ajax/$GROUPS_TIMELINE")
    }
}
