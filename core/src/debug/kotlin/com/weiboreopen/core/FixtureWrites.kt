package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class FixtureWrites(
    private val fixtures: FixtureCatalog,
) {
    private val favorite = mutableMapOf("1004" to true)
    private val liked = mutableMapOf<String, Boolean>()
    private val commentLikes = mutableMapOf<String, Boolean>()
    private val following = mutableMapOf<String, Boolean>()
    private val follows: (JsonElement) -> Boolean = { user ->
        following[user.fields.text("id")] ?: (user.fields.flag("following") == true)
    }
    private val rootComments = mutableMapOf<String, MutableList<JsonObject>>()
    private val replies = mutableMapOf<String, MutableList<JsonObject>>()
    private val addedComments = mutableMapOf<String, Int>()
    private val uploaded = mutableSetOf<String>()
    private val created = mutableListOf<JsonObject>()
    private val deleted = mutableSetOf<String>()
    private val visibility = mutableMapOf<String, String>()
    val social = FixtureSocial(fixtures, this, follows)
    var commentPagination = false
    var bodyFidelity = false
    var authorSearchPosts: List<JsonElement> = emptyList()
    private var nextId = FIRST_NEW_ID
    val newPosts: List<JsonObject> get() = created.filter(::visible)
    val posts: List<JsonElement> get() = (newPosts.asReversed() + fixtures.posts).filter(::visible)

    fun visible(post: JsonElement): Boolean = post.fields.text("id") !in deleted

    val likedPosts: List<JsonElement>
        get() = posts.filter { liked[it.fields.text("id")] ?: (it.fields.flag("liked") == true) }

    fun mutate(
        path: String,
        body: String,
        contentType: String?,
    ): JsonElement? =
        if (path == "/ajax/statuses/uploadPic") {
            upload(body, contentType)
        } else {
            mutateFields(path, writeFields(body, contentType))
        }

    private fun upload(
        body: String,
        contentType: String?,
    ): JsonElement? {
        if (contentType?.startsWith("multipart/form-data;") != true || "name=\"pic\"" !in body) return null
        val pid = "sample-picture-${nextId++}"
        uploaded += pid
        return fixtureSuccess(fixtureObject("pid" to pid))
    }

    private fun mutateFields(
        path: String,
        fields: Map<String, String>,
    ): JsonElement? =
        when (path) {
            "/ajax/friendships/create" -> follow(fields["friend_uid"], true)
            "/ajax/friendships/destory" -> follow(fields["uid"], false)
            "/ajax/statuses/createFavorites" -> interact(fields["id"], favorite, true)
            "/ajax/statuses/destoryFavorites" -> interact(fields["id"], favorite, false)
            "/ajax/statuses/setLike" -> interact(fields["id"], liked, true)
            "/ajax/statuses/cancelLike" -> interact(fields["id"], liked, false)
            "/ajax/comments/create" -> addComment(fields, reply = false)
            "/ajax/comments/reply" -> addComment(fields, reply = true)
            "/ajax/statuses/repost" -> addPost(fields, repost = true)
            "/ajax/statuses/update" -> addPost(fields, repost = false)
            "/ajax/statuses/destroy" -> delete(fields["id"])
            "/ajax/statuses/modifyVisible" -> changeVisibility(fields["id"], fields["visible"])
            else -> mutateSocial(path, fields)
        }

    private fun mutateSocial(
        path: String,
        fields: Map<String, String>,
    ): JsonElement? =
        when (path) {
            "/ajax/statuses/updateLike", "/ajax/statuses/destroyLike" ->
                fields["object_id"]
                    ?.takeIf { fields["object_type"] == "comment" && findComment(it) != null }
                    ?.let { id ->
                        commentLikes[id] = path.endsWith("/updateLike")
                        fixtureSuccess()
                    }
            else -> social.mutate(path, fields)
        }

    private fun delete(id: String?): JsonElement? =
        post(id)?.fields?.text("id")?.let {
            deleted += it
            fixtureSuccess()
        }

    private fun changeVisibility(
        id: String?,
        value: String?,
    ): JsonElement? {
        val key = post(id).fields.text("id")
        if (key == null || value == null || PostVisibility.entries.none { it.apiValue == value }) return null
        visibility[key] = value
        return fixtureSuccess()
    }

    fun show(id: String?): JsonElement? = post(id)?.let { fixtureSuccess(decorate(it)) }

    fun decorate(status: JsonElement): JsonObject {
        val id = status.fields.text("id")
        val patches = mutableMapOf<String, JsonElement>()
        social.detailPages.likes(id)?.let { patches["attitudes_count"] = JsonPrimitive(it.size) }
        social.detailPages.reposts(id)?.let { patches["reposts_count"] = JsonPrimitive(it.size) }
        if (id == fixtures.mainPostId || id in favorite) patches["favorited"] = JsonPrimitive(favorite[id] == true)
        liked[id]?.let { enabled ->
            patches["liked"] = JsonPrimitive(enabled)
            val base = social.detailPages.likes(id)?.size ?: status.fields.text("attitudes_count")?.toIntOrNull() ?: 0
            val wasLiked = status.fields.flag("liked") == true
            patches["attitudes_count"] = JsonPrimitive((base + enabled.compareTo(wasLiked)).coerceAtLeast(0))
        }
        val count = status.fields.text("comments_count")?.toIntOrNull() ?: 0
        val added = addedComments[id] ?: 0
        if (added > 0) patches["comments_count"] = JsonPrimitive(count + added)
        visibility[id]?.let { patches["visible"] = JsonPrimitive(it) }
        return JsonObject(status.fields + patches)
    }

    fun decoratePage(page: JsonElement): JsonElement {
        val data = page.content.fields
        val statuses = JsonArray(data["statuses"].rows.filter(::visible).map(::decorate))
        return fixtureSuccess(JsonObject(data + ("statuses" to statuses)))
    }

    fun favorites(page: Int): JsonElement {
        val posts = favorite.filterValues { it }.keys.mapNotNull(::post)
        val wrapped = posts.map { JsonObject(mapOf("status" to decorate(it))) }
        return fixturePage("favorites", wrapped, page)
    }

    fun profile(uid: String?): JsonElement? {
        val user = user(uid) ?: return null
        val following = follows(user)
        val profile = JsonObject(social.decorateUser(user) + ("following" to JsonPrimitive(following)))
        return fixtureSuccess(JsonObject(mapOf("user" to profile)))
    }

    fun comments(
        id: String?,
        level: String?,
        flow: String?,
        cursor: String?,
    ): JsonElement? =
        when (level) {
            "0" -> post(id)?.let { rootComments(id, flow, cursor) }
            "1" -> findComment(id)?.let { childComments(id, flow, cursor) }
            else -> null
        }

    private fun rootComments(
        id: String?,
        flow: String?,
        cursor: String?,
    ): JsonElement {
        val sample =
            when {
                bodyFidelity -> "comments-body-fidelity"
                commentPagination && social.detailPages.enabled -> "comments-paginated"
                else -> "comments"
            }
        val legacy =
            if (id == fixtures.mainPostId) fixtures.json(sample) else fixtureSuccess(JsonArray(emptyList()))
        val rows = legacy.content.rows + rootComments[id].orEmpty()
        return commentPage(rows.map(::decorateComment), flow, cursor)
    }

    private fun childComments(
        id: String?,
        flow: String?,
        cursor: String?,
    ): JsonElement {
        val legacy =
            when {
                id != fixtures.mainCommentId -> emptyList()
                bodyFidelity ->
                    fixtures
                        .json("comments-body-fidelity")
                        .content.rows
                        .single()
                        .fields["comments"]
                        .rows
                else -> fixtures.json("replies").content.rows
            }
        val rows = legacy + replies[id].orEmpty()
        return commentPage(rows.map(::decorateComment), flow, cursor)
    }

    private fun decorateComment(comment: JsonElement): JsonElement {
        val id = comment.fields.text("id")
        val current = replies[id].orEmpty()
        val children = comment.fields["comments"].rows + current
        val patch = mutableMapOf<String, JsonElement>()
        if (children.isNotEmpty()) patch["comments"] = JsonArray(children.map(::decorateComment))
        if (current.isNotEmpty()) patch["total_number"] = JsonPrimitive(children.size)
        commentLikes[id]?.let { enabled ->
            val wasLiked = comment.fields.flag("liked") == true
            val count = comment.fields.text("like_counts")?.toIntOrNull() ?: 0
            patch["liked"] = JsonPrimitive(enabled)
            patch["like_counts"] = JsonPrimitive((count + enabled.compareTo(wasLiked)).coerceAtLeast(0))
        }
        return JsonObject(comment.fields + patch)
    }

    private fun addComment(
        fields: Map<String, String>,
        reply: Boolean,
    ): JsonElement? {
        val statusId = fields["id"]
        val text = fields["comment"]
        val parentId = fields["cid"].takeIf { reply }
        val parent = findComment(parentId)
        val valid = statusId != null && post(statusId) != null && !text.isNullOrBlank() && (!reply || parent != null)
        val pictureId = fields["pic_id"]?.takeIf(String::isNotBlank)
        val validPicture = pictureId == null || (!reply && pictureId in uploaded)
        if (!valid || !validPicture) return null
        val pictures =
            if (pictureId == null) {
                emptyMap()
            } else {
                mapOf(
                    "pic_ids" to JsonArray(listOf(JsonPrimitive(pictureId))),
                    "pic_infos" to fixturePictures(listOf(pictureId)),
                )
            }
        return storeComment(
            requireNotNull(statusId),
            requireNotNull(text),
            parent,
            fields["is_repost"] == "1",
            pictures,
        )
    }

    private fun storeComment(
        statusId: String,
        text: String,
        parent: JsonElement?,
        alsoRepost: Boolean,
        pictures: Map<String, JsonElement>,
    ): JsonElement {
        val comment =
            JsonObject(
                fixtureObject("id" to (nextId++).toString(), "text_raw" to text, "created_at" to FIXTURE_DATE) +
                    mapOf("user" to fixtures.localUser) + pictures +
                    (parent?.let { mapOf("reply_comment" to it) } ?: emptyMap()),
            )
        val parentId = parent.fields.text("id")
        val rootId =
            parent.fields.text("rootid") ?: parentId?.let { id ->
                if (fixtures
                        .json("replies")
                        .content.rows
                        .any { it.fields.text("id") == id }
                ) {
                    fixtures.mainCommentId
                } else {
                    id
                }
            }
        addedComments[statusId] = (addedComments[statusId] ?: 0) + 1
        if (rootId != null) {
            replies.getOrPut(rootId, ::mutableListOf) += JsonObject(comment + ("rootid" to JsonPrimitive(rootId)))
        } else {
            rootComments.getOrPut(statusId, ::mutableListOf) += comment
        }
        if (alsoRepost) addPost(mapOf("id" to statusId, "status" to text), repost = true)
        return fixtureSuccess(JsonObject(mapOf("comment" to comment)))
    }

    private fun addPost(
        fields: Map<String, String>,
        repost: Boolean,
    ): JsonElement? {
        val original = if (repost) post(fields["id"]) else null
        val pics = fields["pic_id"].orEmpty().split(',').filter(String::isNotBlank)
        if ((repost && original == null) || !uploaded.containsAll(pics)) return null
        val id = (nextId++).toString()
        val text = fields["status"].orEmpty()
        val statusFields =
            fixtureObject("id" to id, "mblogid" to id, "text_raw" to text, "created_at" to FIXTURE_DATE).toMutableMap()
        statusFields["user"] = fixtures.localUser
        if (original != null) statusFields["retweeted_status"] = original
        if (pics.isNotEmpty()) statusFields["pic_infos"] = fixturePictures(pics)
        val status = JsonObject(statusFields)
        created += status
        fields["visible"]?.let { visibility[id] = it }
        return fixtureSuccess(JsonObject(mapOf("status" to decorate(status))))
    }

    private fun fixturePictures(ids: List<String>): JsonObject =
        JsonObject(ids.associateWith { JsonObject(mapOf("largest" to fixtureObject("url" to "/media/cover.jpg"))) })

    private fun interact(
        id: String?,
        state: MutableMap<String, Boolean>,
        enabled: Boolean,
    ): JsonElement? =
        id?.takeIf { post(it) != null }?.let { key ->
            state[key] = enabled
            fixtureSuccess()
        }

    private fun follow(
        uid: String?,
        enabled: Boolean,
    ): JsonElement? =
        uid?.takeIf { user(it) != null }?.let { key ->
            following[key] = enabled
            if (!enabled) social.clearSpecialFollow(key)
            profile(key)
        }

    fun post(id: String?): JsonElement? =
        when {
            id.isNullOrBlank() -> null
            id == fixtures.mainPostId || id == fixtures.shown.fields.text("mblogid") -> fixtures.shown
            else ->
                social.detailPages.post(id) ?: (
                    created + fixtures.posts + authorSearchPosts +
                        fixtures.posts.mapNotNull { it.fields["retweeted_status"] }
                ).firstOrNull { it.fields.text("id") == id || it.fields.text("mblogid") == id }
        }?.takeIf(::visible)

    fun user(uid: String?): JsonElement? =
        if (uid == null) {
            null
        } else if (uid == fixtures.localUser.fields.text("id")) {
            fixtures.localUser
        } else {
            social.detailPages.user(uid) ?: social.relations.user(uid) ?: fixtures.posts
                .asSequence()
                .map { it.fields["user"] }
                .firstOrNull { it.fields.text("id") == uid }
        }

    private fun findComment(id: String?): JsonElement? {
        val saved = fixtures.json("comments").content.rows + fixtures.json("replies").content.rows
        val all = saved + rootComments.values.flatten() + replies.values.flatten()
        return all.firstOrNull { id != null && it.fields.text("id") == id }
    }

    private companion object {
        const val FIRST_NEW_ID = 2000L
        const val FIXTURE_DATE = "Mon Nov 23 09:20:00 +0800 2026"
    }
}

internal fun fixtureObject(vararg fields: Pair<String, String>): JsonObject =
    JsonObject(fields.associate { (key, value) -> key to JsonPrimitive(value) })

private fun ordered(
    rows: List<JsonElement>,
    flow: String?,
): List<JsonElement> =
    if (flow == CommentOrder.Latest.flow) rows.sortedByDescending { it.fields.text("id")?.toLongOrNull() } else rows

private const val COMMENT_PAGE_SIZE = 20

private fun commentPage(
    rows: List<JsonElement>,
    flow: String?,
    cursor: String?,
): JsonElement {
    val sorted = ordered(rows, flow)
    val start =
        if (cursor ==
            null
        ) {
            0
        } else {
            sorted.indexOfFirst { it.fields.text("id") == cursor }.let { if (it < 0) sorted.size else it + 1 }
        }
    val page = sorted.drop(start).take(COMMENT_PAGE_SIZE)
    val next = if (start + page.size < sorted.size) page.lastOrNull().fields.text("id") else null
    return JsonObject(
        mapOf("ok" to JsonPrimitive(1), "data" to JsonArray(page), "max_id" to JsonPrimitive(next ?: "0")),
    )
}

private fun writeFields(
    body: String,
    contentType: String?,
): Map<String, String> =
    if (contentType?.substringBefore(';') == "application/json") {
        runCatching {
            WeiboJson
                .parseToJsonElement(body)
                .fields
                .mapNotNull { (key, value) ->
                    (value as? JsonPrimitive)?.content?.let { key to it }
                }.toMap()
        }.getOrDefault(emptyMap())
    } else {
        parameters(body)
    }
