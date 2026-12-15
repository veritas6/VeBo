package com.weiboreopen.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class FixtureRelationGraph(
    private val fixtures: FixtureCatalog,
    private val following: (JsonElement) -> Boolean,
) {
    var enabled = false
    private val users by lazy { fixtures.json("profile-relations").content.rows }

    fun user(id: String): JsonElement? = if (enabled) users.firstOrNull { it.fields.text("id") == id } else null

    fun rows(
        owner: String?,
        followers: Boolean,
    ): List<JsonElement>? =
        if (enabled && owner == fixtures.localUser.fields.text("id")) {
            users.filter { if (followers) it.fields.flag("follow_me") == true else following(it) }
        } else {
            null
        }

    fun decorate(user: JsonElement): JsonObject {
        val id = user.fields.text("id")
        val additions =
            when {
                !enabled -> emptyMap()
                id == fixtures.localUser.fields.text("id") ->
                    mapOf(
                        "followers_count" to JsonPrimitive(users.count { it.fields.flag("follow_me") == true }),
                        "friends_count" to JsonPrimitive(users.count(following)),
                    )
                id != null && this.user(id) != null -> mapOf("following" to JsonPrimitive(following(user)))
                else -> emptyMap()
            }
        return JsonObject(user.fields + additions)
    }

    fun notificationTarget(index: Int): JsonElement =
        if (enabled && index % 2 == 0) {
            requireNotNull(fixtures.posts.firstOrNull { it.fields.text("id") == "1004" })
        } else {
            requireNotNull(fixtures.shown)
        }
}
