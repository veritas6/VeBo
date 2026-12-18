package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLDecoder

internal class LoopbackFixtureSession(
    loadAsset: (String) -> ByteArray,
) {
    private val fixtures = FixtureCatalog(loadAsset)
    private val writes = FixtureWrites(fixtures)
    private var firstPageRead = false
    private var muteComparison = false
    private var readingSample: String? = null
    private var mixedImageSave = false

    @Volatile
    var imageObservation: FixtureImageObservation? = null

    @Volatile
    var readingNeighborTrial: ReadingNeighborTrial? = null

    private var timeOrderRead = false

    @Synchronized
    fun configureReadingBc(
        enabled: Boolean,
        calibratedB: Boolean,
        timeOrder: Boolean,
    ) {
        readingSample =
            when {
                timeOrder -> "reading-time-order"
                !enabled -> null
                calibratedB -> "reading-b-calibrated"
                else -> "reading-bc"
            }
        timeOrderRead = false
    }

    @Synchronized
    fun configureMuteComparison(enabled: Boolean) {
        muteComparison = enabled
    }

    @Synchronized
    fun configureProfileRelations(enabled: Boolean) = writes.social.configureProfileRelations(enabled)

    @Synchronized
    fun configureDetailPages(enabled: Boolean) {
        writes.social.detailPages.enabled = enabled
    }

    @Synchronized
    fun configureCommentPagination(enabled: Boolean) {
        writes.commentPagination = enabled
    }

    @Synchronized
    fun configureReadSamples(kind: String?) {
        mixedImageSave = kind == "image-save-mixed"
        writes.bodyFidelity = kind == "body-fidelity"
        fixtures.shortIds = kind == "short-id"
        writes.authorSearchPosts =
            if (kind == "profile-search-2" || kind == "profile-search-2-held") {
                authorSearchFixturePosts(fixtures.posts)
            } else {
                emptyList()
            }
    }

    @Synchronized
    fun configureDmReadStage(stage: String?) = writes.social.configureDmReadStage(stage)

    @Synchronized
    fun advanceDmReadStage(): JsonElement? = if (writes.social.advanceDmReadStage()) fixtureSuccess() else null

    @Synchronized
    fun read(
        path: String,
        query: String,
    ): JsonElement? {
        val params = parameters(query)
        return when (path) {
            "/ajax/$FRIENDS_TIMELINE" -> friends(params)
            "/ajax/$GROUPS_TIMELINE" ->
                fixtures.json("group").takeIf { params["list_id"] == fixtures.channel.containerId }
            "/ajax/$HOT_TIMELINE" -> channel(params)
            "/ajax/feed/allGroups" -> writes.social.read(path, params)
            "/ajax/statuses/show" ->
                if (mixedImageSave && params["id"] == "9801") {
                    val page = fixtures.json("image-save-mixed").content.fields
                    fixtureSuccess(page["statuses"].rows.first())
                } else {
                    writes.show(params["id"])
                }
            "/ajax/statuses/longtext" -> fixtures.json("longtext").takeIf { params["id"] == fixtures.longId }
            "/ajax/statuses/buildComments" ->
                writes.comments(
                    params["id"],
                    params["fetch_level"],
                    params["flow"],
                    params["max_id"],
                )
            "/ajax/statuses/config", "/ajax/config/emojiconfig" -> fixtures.json("emoji")
            else -> discovery(path, params)
        }
    }

    private fun discovery(
        path: String,
        params: Map<String, String>,
    ): JsonElement? =
        when (path) {
            "/ajax/side/hotSearch" -> fixtures.json("hot-search")
            "/ajax/search/all" -> search(params)
            "/ajax/config/get" ->
                fixtureSuccess(
                    fixtureObject(
                        "uid" to requireNotNull(fixtures.localUser.fields.text("id")),
                    ),
                )
            "/ajax/profile/info" -> writes.profile(params["uid"] ?: fixtures.userIdByName(params["screen_name"]))
            "/ajax/profile/detail" -> writes.profile(params["uid"])?.let(::fixtureProfileDetail)
            "/ajax/statuses/mymblog" -> userTimeline(params)
            "/ajax/favorites/all_fav" -> writes.favorites(params.page())
            else -> writes.social.read(path, params)
        }

    @Synchronized
    fun mutate(
        path: String,
        body: String,
        contentType: String?,
    ): JsonElement? = writes.mutate(path, body, contentType)

    private fun friends(params: Map<String, String>): JsonElement? {
        writes.social.groupTimeline(params["list_id"])?.let { return it }
        val group = params["list_id"]?.let(fixtures.groups::get)
        return when (group?.type) {
            "20" -> fixtures.json("group")
            "9" -> fixtures.json("special-group")
            "1", null -> if (group != null || "list_id" !in params) friendPage(params["max_id"]) else null
            else -> null
        }?.let(writes::decoratePage)
    }

    private fun friendPage(cursor: String?): JsonElement? =
        when {
            imageObservation != null ->
                requireNotNull(imageObservation)
                    .takeIf { cursor == null }
                    ?.feed(fixtures.json("reading-time-order"), fixtures.json("visual"))
            mixedImageSave -> fixtures.json("image-save-mixed").takeIf { cursor == null }
            readingSample == "reading-time-order" -> timeOrderPage(cursor)
            readingSample != null ->
                fixtures
                    .json(requireNotNull(readingSample))
                    .takeIf { cursor == null }
                    ?.withReadingNeighborTrial(readingNeighborTrial)
            muteComparison -> fixtures.json("mute-comparison").takeIf { cursor == null }
            else -> defaultFriendPage(cursor)
        }

    private fun timeOrderPage(cursor: String?): JsonElement? {
        val name =
            when (cursor) {
                null -> if (timeOrderRead) "reading-time-refresh" else "reading-time-order"
                "8701" -> "reading-time-older"
                else -> return null
            }
        if (cursor == null) timeOrderRead = true
        return fixtures.json(name)
    }

    private fun defaultFriendPage(cursor: String?): JsonElement? {
        val name =
            when (cursor) {
                null -> if (firstPageRead) "friends-refresh" else "friends-1"
                fixtures.firstCursor -> "friends-2"
                fixtures.secondCursor -> "friends-3"
                fixtures.refreshCursor -> "friends-gap"
                else -> return null
            }
        if (cursor == null) firstPageRead = true
        val page = fixtures.json(name)
        return if (cursor != null || writes.newPosts.isEmpty()) page else withCreatedPosts(page)
    }

    private fun withCreatedPosts(page: JsonElement): JsonElement {
        val data = page.content.fields
        val all = writes.newPosts.asReversed() + data["statuses"].rows
        return fixtureSuccess(JsonObject(data + ("statuses" to JsonArray(all))))
    }

    private fun channel(params: Map<String, String>): JsonElement? =
        fixtures.json("group").takeIf {
            params["group_id"] == fixtures.channel.id &&
                params["containerid"] == fixtures.channel.containerId &&
                params["extparam"] == CHANNEL_EXT_PARAM
        }

    private fun search(params: Map<String, String>): JsonElement {
        val query = params["q"].orEmpty()
        val matching =
            if (query.isBlank()) emptyList() else writes.posts.filter { fixtureText(it).contains(query, true) }
        val cards = matching.map { JsonObject(mapOf("mblog" to writes.decorate(it))) }
        return fixturePage("cards", cards, params.page())
    }

    private fun userTimeline(params: Map<String, String>): JsonElement {
        val since = params["since_id"]?.toLongOrNull()
        val uid = params["uid"]
        val posts =
            writes.posts.filter {
                val id = it.fields.text("id")?.toLongOrNull() ?: 0
                it.fields["user"].fields.text("id") == uid &&
                    (since == null || id > since) &&
                    matchesFeature(it, params["feature"])
            }
        return fixturePage("list", posts.map(writes::decorate), params.page())
    }
}

internal class FixtureCatalog(
    private val loadAsset: (String) -> ByteArray,
) {
    private val assets = mutableMapOf<String, JsonElement>()
    var shortIds = false
    val groups by lazy { groupsOrNull(json("groups"), fixture = true).orEmpty().associateBy(FeedGroup::id) }
    val channel by lazy { groups.values.first { it.type == CHANNEL_GROUP_TYPE } }
    val firstCursor by lazy { cursor(json("friends-1").content.fields) }
    val secondCursor by lazy { cursor(json("friends-2").content.fields) }
    val refreshCursor by lazy { cursor(json("friends-refresh").content.fields) }
    val posts by lazy {
        listOf("friends-1", "friends-2", "friends-3", "friends-refresh", "friends-gap", "visual")
            .flatMap { json(it).content.fields["statuses"].rows }
            .distinctBy { it.fields.text("id") }
    }
    val longId by lazy { posts.first { it.fields.flag("isLongText") == true }.fields.text("mblogid") }
    val shown by lazy { json("show").content }
    val mainPostId by lazy { requireNotNull(shown.fields.text("id")) }
    val mainCommentId by lazy {
        json("comments")
            .content.rows
            .first()
            .fields
            .text("id")
    }
    val localUser by lazy { json("profile").content.fields.getValue("user") }

    fun userIdByName(name: String?): String? =
        (posts.mapNotNull { it.fields["user"] } + localUser)
            .firstOrNull { name != null && it.fields.text("screen_name") == name }
            ?.fields
            ?.text("id")

    fun json(name: String): JsonElement =
        assets.getOrPut(name) {
            val raw = WeiboJson.parseToJsonElement(loadAsset("$name.json").decodeToString())
            if (shortIds) withShortIds(raw) else raw
        }
}

private fun withShortIds(value: JsonElement): JsonElement =
    when (value) {
        is JsonArray -> JsonArray(value.map(::withShortIds))
        is JsonObject -> {
            val fields = value.mapValues { withShortIds(it.value) }
            val shortId =
                when (value.fields.text("id")) {
                    "1000" -> "RepostA1000"
                    "999" -> "OriginalB999"
                    else -> null
                }
            JsonObject(
                if (shortId != null && "mblogid" in value) fields + ("mblogid" to JsonPrimitive(shortId)) else fields,
            )
        }
        else -> value
    }

internal fun parameters(query: String): Map<String, String> =
    query.split('&').filter { '=' in it }.associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8.name())
    }

internal fun fixtureSuccess(data: JsonElement? = null): JsonObject =
    JsonObject(mapOf("ok" to JsonPrimitive(1)) + (data?.let { mapOf("data" to it) } ?: emptyMap()))

internal fun fixturePage(
    key: String,
    rows: List<JsonElement>,
    page: Int,
): JsonElement {
    val start = ((page - 1L) * FIXTURE_PAGE_SIZE).coerceAtMost(rows.size.toLong()).toInt()
    val end = minOf(start + FIXTURE_PAGE_SIZE, rows.size)
    val next = if (end < rows.size) page + 1 else 0
    val data = JsonObject(mapOf(key to JsonArray(rows.subList(start, end)), "next_page" to JsonPrimitive(next)))
    return fixtureSuccess(data)
}

internal fun Map<String, String>.page(): Int = get("page")?.toIntOrNull()?.coerceAtLeast(1) ?: 1

internal fun fixtureText(post: JsonElement): String = post.fields.text("text_raw") ?: post.fields.text("text").orEmpty()

internal fun fixtureProfileDetail(profilePayload: JsonElement): JsonElement? {
    val user = profilePayload.content.fields["user"].fields
    val uid = user.text("idstr") ?: user.text("id") ?: return null
    val location = user.text("location").orEmpty()
    return fixtureSuccess(
        JsonObject(
            buildMap {
                put("uid", JsonPrimitive(uid))
                user.text("gender")?.let { put("gender", JsonPrimitive(it)) }
                user.text("description")?.let { put("description", JsonPrimitive(it)) }
                user.text("verified_reason")?.let { put("verified_reason", JsonPrimitive(it)) }
                if (location.isNotBlank()) {
                    put("location", JsonPrimitive(location))
                    put("ip_location", JsonPrimitive("IP属地：${location.substringBefore(' ')}"))
                }
                put("created_at", JsonPrimitive("2013-06-18 09:20:00"))
                put("birthday", JsonPrimitive("11-27 射手座"))
            },
        ),
    )
}

private const val FIXTURE_PAGE_SIZE = 10
