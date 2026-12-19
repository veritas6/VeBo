package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class FixtureSocial(
    private val fixtures: FixtureCatalog,
    private val writes: FixtureWrites,
    follows: (JsonElement) -> Boolean,
) {
    val relations = FixtureRelationGraph(fixtures, follows)
    val detailPages = FixtureDetailPages(fixtures)

    fun configureProfileRelations(enabled: Boolean) {
        relations.enabled = enabled
    }

    private val mentionNoticeCount get() = if (relations.enabled) 2 else 1

    private val users by lazy {
        (fixtures.posts.mapNotNull { it.fields["user"] } + fixtures.localUser).distinctBy(::userId)
    }
    private val peers by lazy { users.filter { userId(it) != userId(fixtures.localUser) }.take(2) }
    private val conversations by lazy {
        peers
            .associate { peer ->
                val entries = mutableListOf(message(peer, "合成会话消息", false))
                requireNotNull(userId(peer)) to entries
            }.toMutableMap()
    }
    private var dmReadStage: String? = null

    fun configureDmReadStage(stage: String?) {
        dmReadStage = stage?.takeIf { it in DM_READ_STAGES }
        when (dmReadStage) {
            "links" -> {
                appendIncoming("查看 https://example.org/inbox 和 http://t.cn/local-only。")
                appendIncoming("http://t.cn/synthetic")
                val service = peers.last()
                val history = conversations.getValue(requireNotNull(userId(service)))
                history.add(message(service, "http://t.cn/brief", false))
            }
            "replacement" -> appendIncoming("合成新会话消息")
            "long-incoming" -> appendIncoming(LONG_INCOMING)
            "dynamic-replaced" -> appendIncoming("合成动态会话消息")
        }
    }

    fun advanceDmReadStage(): Boolean {
        if (dmReadStage != "dynamic") return false
        appendIncoming("合成动态会话消息")
        dmReadStage = "dynamic-replaced"
        return true
    }

    private fun appendIncoming(text: String) {
        val peer = peers.first()
        conversations.getValue(requireNotNull(userId(peer))).add(message(peer, text, false))
    }

    private fun unreadFor(uid: String): Int {
        val history = conversations.getValue(uid)
        if (history.lastOrNull()?.fields?.flag("from_self") == true) return 0
        return when (dmReadStage) {
            "dynamic" -> 0
            "dynamic-replaced", "long-incoming", null -> if (uid == userId(peers.first())) 1 else 0
            else -> 1
        }
    }

    private val isDynamicRead get() = dmReadStage == "dynamic" || dmReadStage == "dynamic-replaced"

    private val blocked = mutableSetOf<String>()
    private val special = mutableMapOf<String, Boolean>()
    private val custom = linkedMapOf<String, String>()
    private val renamed = mutableMapOf<String, String>()
    private val deletedGroups = mutableSetOf<String>()
    private val members = mutableMapOf<String, MutableSet<String>>()
    private var nextMessage = FIRST_MESSAGE_ID
    private var nextGroup = FIRST_GROUP_ID

    fun read(
        path: String,
        params: Map<String, String>,
    ): JsonElement? =
        when (path) {
            "/ajax/message/unread" ->
                fixtureSuccess(
                    fixtureObject(
                        "comments" to if (isDynamicRead) "0" else "2",
                        "mentions" to if (isDynamicRead) "0" else mentionNoticeCount.toString(),
                        "likes" to if (isDynamicRead) "0" else "3",
                        "dm" to conversations.keys.sumOf(::unreadFor).toString(),
                    ),
                )
            "/ajax/comments/to_me" -> notifications(2, params, "合成评论通知")
            "/ajax/statuses/mentions" -> notifications(mentionNoticeCount, params, "合成提及通知")
            "/ajax/attitudes/to_me" -> notifications(LIKE_NOTICE_COUNT, params, "合成点赞通知")
            "/ajax/direct_messages/contacts" -> threads()
            "/ajax/direct_messages/conversation" -> history(params)
            "/ajax/feed/allGroups" -> groups()
            "/ajax/profile/getGroupList" -> userGroupList(params["uid"])
            else -> readPosts(path, params) ?: readUsers(path, params)
        }

    private fun readPosts(
        path: String,
        params: Map<String, String>,
    ): JsonElement? =
        when (path) {
            "/ajax/statuses/repostTimeline" -> reposts(params)
            "/ajax/statuses/editHistory" -> revisions(params)
            "/ajax/feed/discoverHot" -> hot(params)
            "/ajax/statuses/likelist" -> feed(writes.likedPosts, params)
            "/ajax/profile/searchblog" ->
                feed(
                    (writes.posts + writes.authorSearchPosts).filter {
                        userId(it.fields["user"]) == params["uid"] &&
                            fixtureText(it).contains(params["q"].orEmpty(), true)
                    },
                    params,
                )
            else -> null
        }

    private fun readUsers(
        path: String,
        params: Map<String, String>,
    ): JsonElement? =
        when (path) {
            "/ajax/attitudes/show" ->
                writes.post(params["id"])?.let { post ->
                    val liked = writes.decorate(post).fields.flag("liked") == true
                    val rows = detailPages.likes(params["id"]) ?: peers
                    userPage(if (liked) listOf(fixtures.localUser) + rows else rows, params)
                }
            "/ajax/search/users" -> userPage(matchingUsers(params), params)
            "/ajax/search/suggestions/at_users" -> fixtureSuccess(JsonArray(matchingUsers(params)))
            "/ajax/friendships/friends", "/ajax/friendships/followers" ->
                userPage(
                    (relations.rows(params["uid"], path.endsWith("/followers")) ?: users)
                        .filter { userId(it) != params["uid"] && userId(it) !in blocked },
                    params,
                )
            "/ajax/setting/getFilteredUsers" -> userPage(users.filter { userId(it) in blocked }, params)
            else -> null
        }

    private fun matchingUsers(params: Map<String, String>) =
        users.filter {
            it.fields
                .text("screen_name")
                .orEmpty()
                .contains(params["q"].orEmpty(), true)
        }

    private fun userPage(
        rows: List<JsonElement>,
        params: Map<String, String>,
    ) = fixturePage("users", rows.map(::decorateUser), params.page())

    private fun feed(
        rows: List<JsonElement>,
        params: Map<String, String>,
    ) = fixturePage("statuses", rows.map(writes::decorate), params.page())

    private fun hot(params: Map<String, String>): JsonElement {
        val max = params["max_id"]?.toLongOrNull()
        val posts = writes.posts.sortedByDescending { it.fields.text("id")?.toLongOrNull() }
        val page = feed(posts.filter { max == null || (it.fields.text("id")?.toLongOrNull() ?: 0) < max }, params)
        val data = page.content.fields
        val last =
            data["statuses"]
                .rows
                .lastOrNull()
                .fields
                .text("id")
        return if (nextPage(data) != null && last != null) {
            fixtureSuccess(JsonObject(data + ("max_id" to JsonPrimitive(last))))
        } else {
            page
        }
    }

    private fun reposts(params: Map<String, String>): JsonElement? {
        val target = writes.post(params["id"]) ?: return null
        val id = target.fields.text("id")
        val existing = writes.posts.filter { it.fields["retweeted_status"].fields.text("id") == id }
        val rows = detailPages.reposts(id) ?: listOf(syntheticRepost(target))
        return feed(existing + rows, params)
    }

    private fun syntheticRepost(target: JsonElement): JsonObject =
        JsonObject(
            fixtureObject("id" to "3900", "text_raw" to "合成转发", "created_at" to DATE) +
                mapOf("retweeted_status" to target, "user" to peers.first()),
        )

    private fun revisions(params: Map<String, String>): JsonElement? {
        val post = params["mid"]?.takeIf(String::isNotBlank)?.let(writes::post) ?: return null
        val page = params["page"]?.toIntOrNull()?.takeIf { it > 0 } ?: 1
        val rows =
            if (post.fields.count("edit_count") > 0) {
                listOf(
                    fixtureObject("text_raw" to fixtureText(post), "created_at" to DATE),
                    fixtureObject("text_raw" to "合成旧版本", "created_at" to DATE),
                )
            } else {
                emptyList()
            }
        val pageRows = if (page == 1) rows else emptyList()
        return JsonObject(
            mapOf(
                "ok" to JsonPrimitive(1),
                "statuses" to JsonArray(pageRows),
                "total" to JsonPrimitive(rows.size),
            ),
        )
    }

    private fun notifications(
        count: Int,
        params: Map<String, String>,
        text: String,
    ): JsonElement {
        val rows =
            (1..count).map { index ->
                JsonObject(
                    fixtureObject("id" to index.toString(), "text" to text, "created_at" to DATE) +
                        mapOf("user" to peers.first(), "status" to relations.notificationTarget(index)),
                )
            }
        val matching =
            rows.filter {
                (
                    it.fields
                        .text(
                            "id",
                        )?.toIntOrNull() ?: 0
                ) > (params["max_id"]?.toIntOrNull() ?: 0)
            }
        return fixtureSuccess(JsonObject(mapOf("list" to JsonArray(matching), "max_id" to JsonPrimitive(0))))
    }

    private fun threads(): JsonElement =
        fixtureSuccess(
            JsonArray(
                conversations.mapNotNull { (uid, history) ->
                    val last = history.lastOrNull() ?: return@mapNotNull null
                    JsonObject(
                        fixtureObject(
                            "unread_count" to unreadFor(uid).toString(),
                            "is_subscription" to if (uid == userId(peers.last())) "1" else "0",
                        ) +
                            mapOf("user" to requireNotNull(writes.user(uid)), "last_message" to last),
                    )
                },
            ),
        )

    private fun history(params: Map<String, String>): JsonElement? {
        val messages = conversations[params["uid"]] ?: return null
        val maxId = params["max_id"]?.toLongOrNull()
        val rows =
            if (emptyHistory(params["uid"])) {
                emptyList()
            } else {
                messages.filter { maxId == null || (it.fields.text("id")?.toLongOrNull() ?: 0) < maxId }
            }
        return fixtureSuccess(JsonArray(rows))
    }

    private fun emptyHistory(peer: String?): Boolean =
        when (dmReadStage) {
            "empty" -> peer == userId(peers.first())
            "links" -> peer == userId(peers.last())
            else -> false
        }

    private fun message(
        sender: JsonElement,
        text: String,
        self: Boolean,
    ) = fixtureObject(
        "id" to (nextMessage++).toString(),
        "sender_id" to requireNotNull(userId(sender)),
        "text" to text,
        "created_at" to DATE,
        "from_self" to if (self) "1" else "0",
    )

    fun mutate(
        path: String,
        fields: Map<String, String>,
    ): JsonElement? =
        when (path) {
            "/ajax/direct_messages/send" -> send(fields)
            "/ajax/direct_messages/destroy_batch" -> deleteThread(fields)
            "/ajax/direct_messages/destroy" -> deleteMessage(fields)
            "/ajax/friendships/specialAdd" -> specialFollow(fields, true)
            "/ajax/friendships/specialDestory" -> specialFollow(fields, false)
            "/ajax/statuses/filterUser" ->
                if (fields["status"] == "1" && fields["interact"] == "1" && fields["follow"] == "1") {
                    toggle(fields["uid"], blocked, true)
                } else {
                    null
                }
            "/ajax/statuses/deleteFilters" -> toggle(fields["uid"], blocked, false)
            else -> mutateGroup(path, fields)
        }

    private fun deleteThread(fields: Map<String, String>): JsonElement? {
        val uid = fields["uid"]?.takeIf(String::isNotBlank) ?: return null
        return if (conversations.remove(uid) != null) fixtureSuccess(fixtureObject("result" to "true")) else null
    }

    private fun deleteMessage(fields: Map<String, String>): JsonElement? {
        val id = fields["id"]?.takeIf(String::isNotBlank) ?: return null
        val removed = conversations.values.any { list -> list.removeAll { it.fields.text("id") == id } }
        return if (removed) fixtureSuccess(fixtureObject("id" to id, "result" to "true")) else null
    }

    private fun send(fields: Map<String, String>): JsonElement? {
        val uid = fields["uid"]?.takeIf { writes.user(it) != null }
        val text = fields["text"]?.takeUnless(String::isBlank)
        if (uid == null || text == null) return null
        val message = message(fixtures.localUser, text, true)
        conversations.getOrPut(uid, ::mutableListOf).add(message)
        return fixtureSuccess(message)
    }

    private fun specialFollow(
        fields: Map<String, String>,
        enabled: Boolean,
    ): JsonElement? {
        val uid = fields["touid"]?.takeIf { writes.user(it) != null } ?: return null
        special[uid] = enabled
        return JsonObject(mapOf("ok" to JsonPrimitive(1), "result" to JsonPrimitive(true)))
    }

    fun clearSpecialFollow(uid: String) {
        if (uid in special) special[uid] = false
    }

    fun decorateUser(user: JsonElement): JsonObject {
        val uid = userId(user)
        val specialField = special[uid]?.let { mapOf("special_follow" to JsonPrimitive(it)) }.orEmpty()
        val blockField = if (uid != null && uid in blocked) mapOf("block" to JsonPrimitive(true)) else emptyMap()
        return JsonObject(relations.decorate(user) + specialField + blockField)
    }

    private fun toggle(
        uid: String?,
        set: MutableSet<String>,
        enabled: Boolean,
    ): JsonElement? {
        val id = uid?.takeIf { writes.user(it) != null } ?: return null
        if (enabled) set.add(id) else set.remove(id)
        return fixtureSuccess()
    }

    private fun groups(): JsonElement {
        val original = fixtures.json("groups")
        val data = original.content.fields
        val existing =
            data["groups"].rows.mapNotNull { row ->
                val id = row.fields.text("gid") ?: row.fields.text("list_id")
                if (id in deletedGroups) {
                    null
                } else {
                    renamed[id]?.let { name ->
                        JsonObject(row.fields + mapOf("title" to JsonPrimitive(name), "name" to JsonPrimitive(name)))
                    } ?: row
                }
            }
        return fixtureSuccess(
            JsonObject(
                data + ("groups" to JsonArray(existing + custom.map { (id, name) -> group(id, name) })),
            ),
        )
    }

    private fun group(
        id: String,
        name: String,
    ) = fixtureObject(
        "idstr" to id,
        "gid" to id,
        "name" to name,
        "type" to "20",
        "fixture_can_rename" to "1",
        "fixture_can_delete" to "1",
        "apipath" to FRIENDS_TIMELINE,
        "member_count" to members[id].orEmpty().size.toString(),
    )

    fun groupTimeline(id: String?): JsonElement? {
        if (fixtures.groups[id]?.type == "9" && special.isNotEmpty()) {
            val existing =
                fixtures
                    .json("special-group")
                    .content.fields["statuses"]
                    .rows
            val posts =
                (existing + writes.posts.filter { special[userId(it.fields["user"])] == true })
                    .distinctBy { it.fields.text("id") }
                    .filter {
                        writes.visible(it) &&
                            special[userId(it.fields["user"])] != false
                    }
            return fixturePage("statuses", posts.map(writes::decorate), 1)
        }
        return members[id]?.let { uids ->
            fixturePage("statuses", writes.posts.filter { userId(it.fields["user"]) in uids }.map(writes::decorate), 1)
        }
    }

    private fun userGroupList(uid: String?): JsonElement? {
        val id = uid?.takeIf { writes.user(it) != null } ?: return null
        val joined =
            members.entries
                .filter { (_, uids) -> id in uids }
                .map { (groupId, _) ->
                    val name = custom[groupId] ?: renamed[groupId] ?: fixtures.groups[groupId]?.name ?: groupId
                    group(groupId, name)
                }
        return fixtureSuccess(JsonArray(joined))
    }

    private fun mutateGroup(
        path: String,
        fields: Map<String, String>,
    ): JsonElement? =
        when (path) {
            "/ajax/profile/createGroup" -> createGroup(fields["name"])
            "/ajax/profile/updateGroup" -> renameGroup(fields)
            "/ajax/profile/destroyGroup" -> deleteGroup(fields["list_id"])
            "/ajax/profile/setGroup" -> setGroupMembers(fields)
            else -> null
        }

    private fun createGroup(name: String?): JsonElement? {
        if (name.isNullOrBlank()) return null
        val id = (nextGroup++).toString()
        custom[id] = name
        members[id] = mutableSetOf()
        return fixtureSuccess(group(id, name))
    }

    private fun renameGroup(fields: Map<String, String>): JsonElement? {
        val id = fields["list_id"]
        val name = fields["name"]?.takeUnless(String::isBlank)
        if (id == null || name == null || !permitted(id, FeedGroup::canRename)) return null
        if (id in custom) custom[id] = name else renamed[id] = name
        return fixtureSuccess()
    }

    private fun deleteGroup(id: String?): JsonElement? {
        if (id == null || !permitted(id, FeedGroup::canDelete)) return null
        custom.remove(id)
        deletedGroups.add(id)
        renamed.remove(id)
        members.remove(id)
        return fixtureSuccess()
    }

    private fun permitted(
        id: String,
        capability: (FeedGroup) -> Boolean?,
    ): Boolean = id !in deletedGroups && (id in custom || fixtures.groups[id]?.let(capability) == true)

    private fun setGroupMembers(fields: Map<String, String>): JsonElement? {
        val uids =
            fields["uids"]
                .orEmpty()
                .split(',')
                .filter(String::isNotBlank)
        val targetIds =
            fields["list_ids"]
                .orEmpty()
                .split(',')
                .filter(String::isNotBlank)
                .toSet()
        val valid = uids.isNotEmpty() && uids.all { writes.user(it) != null } && targetIds.all { it in members }
        if (!valid) return null
        for ((groupId, set) in members) {
            for (uid in uids) {
                if (groupId in targetIds) set.add(uid) else set.remove(uid)
            }
        }
        return fixtureSuccess(JsonObject(mapOf("result" to JsonPrimitive(true))))
    }

    private companion object {
        const val LIKE_NOTICE_COUNT = 3
        const val FIRST_MESSAGE_ID = 4000L
        const val FIRST_GROUP_ID = 7000L
        const val DATE = "Mon Nov 23 09:20:00 +0800 2026"
        val DM_READ_STAGES =
            setOf("initial", "replacement", "empty", "long-incoming", "dynamic", "dynamic-replaced", "links")
        const val LONG_INCOMING =
            "这是一条专门用于离线私信排版验收的合成长消息，内容连续且没有人工换行。" +
                "阅读时应自然折成多行，左侧边缘对齐并保留合理的内边距，同时完整显示最后一句。" +
                "打开键盘之后，聊天列表仍应让刚收到的消息尽可能可见，不与输入区发生重叠。" +
                "本段仅用于测试长消息的布局和自然换行，不代表任何真实账号或真实聊天内容。"
    }
}

private fun userId(user: JsonElement?): String? = user.fields.text("id") ?: user.fields.text("idstr")

internal fun matchesFeature(
    post: JsonElement,
    feature: String?,
): Boolean {
    val status = WeiboPayloads("http://127.0.0.1:1").feedStatus(post) ?: return false
    return when (feature) {
        UserTimelineFilter.Original.feature -> status.repost == null
        UserTimelineFilter.Images.feature -> status.media.any { it is PostMedia.Picture }
        UserTimelineFilter.Videos.feature -> status.videos.isNotEmpty()
        else -> true
    }
}
