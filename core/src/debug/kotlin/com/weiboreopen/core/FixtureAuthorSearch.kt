package com.weiboreopen.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val AUTHOR_SEARCH_POST_COUNT = 12
private const val FIRST_AUTHOR_POST_ID = 8801
private const val SECOND_AUTHOR_POST_ID = 8821

/** Search-specific posts remain outside ordinary fixture sessions. */
internal fun authorSearchFixturePosts(posts: List<JsonElement>): List<JsonElement> =
    listOf("6005", "6003").flatMap { uid ->
        val user = requireNotNull(posts.first { it.fields["user"].fields.text("id") == uid }.fields["user"])
        val prefix = if (uid == "6005") "甲" else "乙"
        List(AUTHOR_SEARCH_POST_COUNT) { index ->
            val id = (if (uid == "6005") FIRST_AUTHOR_POST_ID else SECOND_AUTHOR_POST_ID) + index
            val number = (index + 1).toString().padStart(2, '0')
            JsonObject(
                mapOf(
                    "id" to JsonPrimitive(id),
                    "mblogid" to JsonPrimitive(id.toString()),
                    "created_at" to JsonPrimitive("Mon Nov 23 09:20:00 +0800 2026"),
                    "user" to user,
                    "text_raw" to JsonPrimitive("作者${prefix}分页$number authorpagefixture"),
                ),
            )
        }
    }
