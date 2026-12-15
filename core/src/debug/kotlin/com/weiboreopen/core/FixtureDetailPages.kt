package com.weiboreopen.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Opt-in detail pages; the ordinary fixture graph is unchanged. */
internal class FixtureDetailPages(
    private val fixtures: FixtureCatalog,
) {
    var enabled = false

    private val likeUsers by lazy { (1..PAGE_MEMBERS).map { member(LIKE_UID + it, "详情赞用户", it) } }
    private val repostUsers by lazy { (1..PAGE_MEMBERS).map { member(REPOST_UID + it, "详情转发用户", it) } }
    private val reposts by lazy {
        repostUsers.mapIndexed { index, user ->
            val number = index + 1
            val id = (REPOST_ID + number).toString()
            JsonObject(
                fixtureObject(
                    "id" to id,
                    "mblogid" to id,
                    "text_raw" to "详情转发正文${number.toString().padStart(2, '0')}",
                    "created_at" to "Mon Nov 23 09:20:00 +0800 2026",
                ) + mapOf("user" to user, "retweeted_status" to requireNotNull(fixtures.shown)),
            )
        }
    }

    fun likes(id: String?): List<JsonElement>? = if (enabled && id == fixtures.mainPostId) likeUsers else null

    fun reposts(id: String?): List<JsonElement>? = if (enabled && id == fixtures.mainPostId) reposts else null

    fun user(id: String): JsonElement? =
        if (enabled) (likeUsers + repostUsers).firstOrNull { it.fields.text("id") == id } else null

    fun post(id: String): JsonElement? = if (enabled) reposts.firstOrNull { it.fields.text("id") == id } else null

    private fun member(
        id: Int,
        prefix: String,
        number: Int,
    ) = JsonObject(
        fixtureObject("id" to id.toString(), "screen_name" to "$prefix${number.toString().padStart(2, '0')}"),
    )

    private companion object {
        const val PAGE_MEMBERS = 14
        const val LIKE_UID = 8200
        const val REPOST_UID = 8300
        const val REPOST_ID = 8400
    }
}
