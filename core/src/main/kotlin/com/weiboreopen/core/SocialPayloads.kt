package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

internal class SocialPayloads(
    private val loopbackOrigin: String?,
) {
    fun unread(payload: JsonElement): UnreadSummary {
        val fields = payload.content.fields
        return UnreadSummary(
            comments = fields.count("comments", "cmt"),
            mentions = fields.count("mentions", "mention_status"),
            likes = fields.count("likes", "attitude", "attitudes"),
            followers = fields.count("followers", "follower"),
            directMessages = fields.count("directMessages", "direct_messages", "dm"),
        )
    }

    fun notifications(
        payload: JsonElement,
        category: MessageCategory,
    ): NotificationPage? {
        val data = payload.content
        val notifications =
            messageRows(
                data,
                "notifications",
                "comments",
                "statuses",
                "attitudes",
                "likes",
                "attitude_list",
                "attitudes_list",
                "cmt_list",
                "data",
                "list",
            )?.mapComplete { notification(it, category) } ?: return null
        return NotificationPage(
            notifications.distinctBy(NotificationItem::id),
            cursor(data.fields) ?: cursor(payload.fields),
        )
    }

    private fun notification(
        value: JsonElement,
        category: MessageCategory,
    ): NotificationItem? {
        val fields = value.fields
        val users = fields["users"].rows
        val actor = author(fields["user"] ?: fields["actor"] ?: users.firstOrNull())
        val likedComment = fields["comment"].fields.takeIf { category == MessageCategory.Likes && it.isNotEmpty() }
        val target = likedComment ?: notificationTarget(fields)
        val statusId =
            likedComment?.get("status").fields.identifier()
                ?: target.identifier()
                ?: fields.text("status_id")
        return actor?.let { resolvedActor ->
            val id = notificationId(fields, category, statusId, resolvedActor.id) ?: return@let null
            val defaultBody = defaultNotificationBody(category, fields, users.size, likedComment != null)
            NotificationItem(
                id,
                category,
                resolvedActor,
                fields.visibleBodyText()?.takeIf(String::isNotBlank) ?: defaultBody,
                target.visibleBodyText(),
                statusId,
                parseCreatedAt(fields.text("created_at")),
                mediaUrl(fields.text("pic_url") ?: target.text("pic_url"), loopbackOrigin),
            )
        }
    }

    private fun notificationId(
        fields: Map<String, JsonElement>,
        category: MessageCategory,
        statusId: String?,
        actorId: String,
    ): String? =
        fields.identifier()
            ?: fields.text("cid")
            ?: fields.text("attitude_id")
            ?: statusId?.takeIf { category == MessageCategory.Likes }?.let { "like:$it:$actorId" }

    private fun defaultNotificationBody(
        category: MessageCategory,
        fields: Map<String, JsonElement>,
        userCount: Int,
        isCommentLike: Boolean,
    ): String {
        val likeCount = maxOf(userCount, fields.count("total_number", "count", "like_count", "attitudes_count"))
        val subject = if (isCommentLike) "评论" else "微博"
        return when {
            category != MessageCategory.Likes -> ""
            likeCount > 1 -> "等 $likeCount 人赞了你的$subject"
            else -> "赞了你的$subject"
        }
    }

    private fun notificationTarget(fields: Map<String, JsonElement>): Map<String, JsonElement> =
        notificationTargetKeys.firstNotNullOfOrNull { fields[it] }.fields

    fun threads(payload: JsonElement): List<DirectMessageThread>? =
        messageRows(payload.content, "contacts", "threads", "list")?.mapComplete { thread(it) }

    fun messages(
        payload: JsonElement,
        ownUid: String? = payload.content.fields.text("own_uid"),
        peerUid: String? = null,
    ): List<DirectMessageEntry>? {
        val rows = messageRows(payload.content, "direct_messages", "messages", "list")
        // An unparseable non-empty response must not clear the cache or acknowledge a service thread.
        if (rows == null) return null
        val parsed = rows.mapNotNull { message(it, ownUid, peerUid) }.distinctBy { it.id }
        return parsed.takeIf { rows.isEmpty() || it.isNotEmpty() }
    }

    fun sentMessage(payload: JsonElement): WeiboWriteResult {
        val envelope = payload.fields
        val data = payload.content.fields
        val direct = data["direct_message"].fields
        val message = data["message"].fields
        val id = direct.createdId() ?: message.createdId() ?: data.createdId() ?: envelope.createdId()
        val response = listOf(envelope, data, direct, message)
        val checkedNodes = response + listOf(envelope["direct_message"].fields, envelope["message"].fields)
        val rejected = checkedNodes.any { it.rejectsWrite(strictResultFlag = true) }
        val acknowledged = response.acknowledgesWrite()
        return if (!rejected && (acknowledged || id != null)) {
            WeiboWriteResult(true, id)
        } else {
            WeiboWriteResult(false, reason = WRITE_RESULT_UNCONFIRMED)
        }
    }

    fun deletedMessage(
        payload: JsonElement,
        expectedMessageId: String,
    ): WeiboWriteResult {
        val envelope = payload.fields
        val data = payload.content.fields
        val response = listOf(envelope, data)
        var seenValidId = false
        for (node in response) {
            for (key in writeIdKeys) {
                if (key !in node || node[key] is JsonNull) continue
                if (node.text(key).validCreatedId() != expectedMessageId) return response.deleteFailure()
                seenValidId = true
            }
        }
        return response.deleteReceipt(matchedMessage = seenValidId)
    }

    fun deletedMessageThread(payload: JsonElement): WeiboWriteResult =
        listOf(payload.fields, payload.content.fields).deleteReceipt(matchedMessage = false)

    private fun List<Map<String, JsonElement>>.deleteReceipt(matchedMessage: Boolean): WeiboWriteResult {
        val rejected = any { it.rejectsWrite(strictResultFlag = true) }
        val confirmed = matchedMessage || acknowledgesWrite() || any { it.flag("result") == true }
        return if (!rejected && confirmed) WeiboWriteResult(true) else deleteFailure()
    }

    private fun List<Map<String, JsonElement>>.deleteFailure() =
        WeiboWriteResult(false, reason = writeFailureReason() ?: DELETE_RESULT_UNCONFIRMED)

    private fun thread(item: JsonElement): DirectMessageThread? {
        val fields = item.fields
        val peer = author(fields["user"] ?: fields["peer"] ?: item) ?: return null
        val last = (fields["last_message"] ?: fields["message"] ?: fields["direct_message"]).fields
        return DirectMessageThread(
            peer,
            last.bodyText().ifEmpty { fields.bodyText() },
            parseCreatedAt(last.text("created_at") ?: fields.text("updated_at") ?: fields.text("created_at")),
            fields.count("unread_count", "unread"),
            fields.flag("is_subscription") == true,
            last.identifier() ?: fields.text("last_message_id"),
        )
    }

    fun users(payload: JsonElement): UserPage {
        val data = payload.content
        val users =
            rows(data, "users", "user", "card_group", "list", "data")
                .mapNotNull { DiscoveryPayloads.profile(it, loopbackOrigin) }
        return UserPage(users, nextPage(data.fields) ?: nextPage(payload.fields))
    }

    fun revisions(payload: JsonElement): List<StatusEditRevision> =
        rows(payload.content, "revisions", "statuses", "list").mapIndexed { index, item ->
            val fields = item.fields
            StatusEditRevision(
                fields.text("version")?.toIntOrNull() ?: index + 1,
                fields.visibleBodyText().orEmpty(),
                parseCreatedAt(fields.text("edited_at") ?: fields.text("created_at")),
            )
        }

    fun mentions(payload: JsonElement): List<Author> =
        rows(payload.content, "users", "list", "suggestions").mapNotNull(::author)

    private fun author(value: JsonElement?): Author? {
        val fields = value.fields
        val id = fields.identifier() ?: fields.text("uid") ?: return null
        return Author(
            id,
            fields.text("screen_name") ?: fields.text("name") ?: "微博用户",
            mediaUrl(fields.text("avatar_hd") ?: fields.text("profile_image_url"), loopbackOrigin),
            verified = fields.flag("verified") == true,
            verificationType = fields.text("verified_type")?.toIntOrNull(),
            following = fields.flag("following"),
            followMe = fields.flag("follow_me"),
            verificationTypeExt = fields.text("verified_type_ext")?.toIntOrNull(),
        )
    }
}

internal fun group(payload: JsonElement): FeedGroup? {
    val fields = payload.content.fields
    val group = fields["group"].fields.ifEmpty { fields }
    val checkedNodes = writeReceiptNodes(payload, includeGroup = true)
    if (checkedNodes.any { it.rejectsWrite() }) return null
    return group.toFriendGroup()
}

private fun Map<String, JsonElement>.toFriendGroup(): FeedGroup? {
    val id = text("gid") ?: text("list_id") ?: identifier()
    val name = text("name") ?: text("title")
    if (id.isNullOrBlank() || name.isNullOrBlank()) return null
    return FeedGroup(id, name, text("type"), safeGroupApiPath(text("apipath")), text("containerid"))
}

private val notificationTargetKeys =
    listOf("status", "target_status", "mblog", "target_object", "object", "retweeted_status", "target")

private fun messageRows(
    data: JsonElement?,
    vararg keys: String,
): JsonArray? =
    keys.firstNotNullOfOrNull { data.fields[it] as? JsonArray }
        ?: (data.fields["data"] as? JsonObject)?.let { nested ->
            keys.firstNotNullOfOrNull { nested[it] as? JsonArray }
        }
        ?: (data as? JsonArray)
        ?: JsonArray(emptyList()).takeIf { data.fields.text("total_number") == "0" }

internal inline fun <T> JsonArray.mapComplete(transform: (JsonElement) -> T?): List<T>? =
    map { transform(it) ?: return null }

private fun message(
    item: JsonElement,
    ownUid: String?,
    peerUid: String?,
): DirectMessageEntry? {
    val fields = item.fields
    val id = fields.identifier()
    val sender = fields.text("sender_id") ?: fields["sender"].fields.identifier()
    return if (id == null || sender == null) {
        null
    } else {
        DirectMessageEntry(
            id,
            sender,
            fields.bodyText(),
            parseCreatedAt(fields.text("created_at")),
            fields.flag("from_self") ?: ownUid?.let { sender == it } ?: (peerUid != null && sender != peerUid),
        )
    }
}

private fun rows(
    data: JsonElement?,
    vararg keys: String,
): List<JsonElement> = (keys.firstNotNullOfOrNull { data.fields[it] } ?: data).rows

private fun Map<String, JsonElement>.identifier(): String? = text("idstr") ?: text("id") ?: text("mid")

private fun Map<String, JsonElement>.bodyText(): String = text("text_raw") ?: text("text").orEmpty()

private fun Map<String, JsonElement>.visibleBodyText(): String? =
    text("text_raw") ?: text("text")?.let(RichText::plainText)
