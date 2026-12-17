package com.weiboreopen.core

interface WeiboSocialEndpoints : WeiboSocial

internal class AjaxSocial(
    transport: AjaxTransport,
    loopbackOrigin: String?,
) : WeiboSocialEndpoints,
    WeiboMessages by AjaxMessages(transport, loopbackOrigin),
    WeiboStatusManagement by AjaxStatusManagement(transport, loopbackOrigin),
    WeiboSocialDiscovery by AjaxSocialDiscovery(transport, loopbackOrigin),
    WeiboSocialGraph by AjaxSocialGraph(transport, loopbackOrigin)

private class AjaxMessages(
    private val transport: AjaxTransport,
    loopbackOrigin: String?,
) : WeiboMessages {
    private val payloads = WeiboPayloads(loopbackOrigin)
    private val social = SocialPayloads(loopbackOrigin)

    override suspend fun unreadSummary(): WeiboResult<UnreadSummary> =
        transport.get("message/unread").parse(social::unread)

    override suspend fun notifications(
        category: MessageCategory,
        cursor: String?,
    ): WeiboResult<NotificationPage> =
        when {
            category == MessageCategory.DirectMessages ->
                WeiboResult.Failure(ApiResult.Failure(null, 0, "请使用私信会话入口"))
            !transport.online ->
                transport.get(category.route, "max_id" to cursor).parseRequired { social.notifications(it, category) }
            else -> fetchOnlineNotifications(category, cursor)
        }

    private suspend fun fetchOnlineNotifications(
        category: MessageCategory,
        cursor: String?,
    ): WeiboResult<NotificationPage> {
        var resolved: WeiboResult<NotificationPage> = unrecognizedResponse()
        for (route in category.onlineRoutes) {
            val raw =
                transport.get(
                    route,
                    "max_id" to cursor,
                    refererOverride = category.onlineReferer,
                )
            val result =
                if (raw.isEmptyOnlineInbox()) {
                    WeiboResult.Success(NotificationPage(emptyList(), null))
                } else {
                    raw.parseRequired { social.notifications(it, category) }
                }
            resolved = result
            val challenged = (result as? WeiboResult.Failure)?.result is ApiResult.SessionChallenge
            if (result is WeiboResult.Success || challenged) break
        }
        return resolved
    }

    override suspend fun directMessageThreads(): WeiboResult<List<DirectMessageThread>> =
        if (transport.online) {
            transport.webImGet(
                WebImRead.Contacts,
                "special_source" to "3",
                "add_virtual_user" to "3,4",
                "is_include_group" to "0",
                "need_back" to "0,0",
                "is_include_folder" to "1",
                "count" to "50",
            )
        } else {
            transport.get("direct_messages/contacts")
        }.parseRequired(social::threads)

    override suspend fun directMessageHistory(
        peerUid: String,
        cursor: String?,
    ): WeiboResult<List<DirectMessageEntry>> =
        if (transport.online) {
            transport
                .webImGet(
                    WebImRead.Conversation,
                    "uid" to peerUid,
                    "max_id" to (cursor ?: "0"),
                    "count" to "20",
                    "convert_emoji" to "1",
                    "is_include_group" to "0",
                    "from_contacts" to "1",
                ).parseRequired { social.messages(it, peerUid = peerUid) }
        } else {
            transport
                .get("direct_messages/conversation", "uid" to peerUid, "max_id" to cursor)
                .parseRequired { social.messages(it) }
        }

    override suspend fun sendDirectMessage(
        peerUid: String,
        text: String,
    ): WeiboWriteResult =
        if (transport.online) {
            val reply = transport.webImFormPost("new.json", "uid" to peerUid, "text" to text)
            if (reply is ApiResult.Success) social.sentMessage(reply.payload) else payloads.writeResult(reply)
        } else {
            payloads.writeResult(transport.jsonPost("direct_messages/send", "uid" to peerUid, "text" to text))
        }

    override suspend fun deleteDirectMessageThread(peerUid: String): WeiboWriteResult {
        val reply =
            if (transport.online) {
                transport.webImFormPost("destroy_batch.json", "uid" to peerUid)
            } else {
                transport.jsonPost("direct_messages/destroy_batch", "uid" to peerUid)
            }
        return if (reply is ApiResult.Success) {
            social.deletedMessageThread(reply.payload)
        } else {
            payloads.writeResult(reply)
        }
    }

    override suspend fun deleteDirectMessage(messageId: String): WeiboWriteResult {
        val reply =
            if (transport.online) {
                transport.webImFormPost("destroy.json", "id" to messageId)
            } else {
                transport.jsonPost("direct_messages/destroy", "id" to messageId)
            }
        return if (reply is ApiResult.Success) {
            social.deletedMessage(reply.payload, messageId)
        } else {
            payloads.writeResult(reply)
        }
    }
}

private suspend fun <T> ApiResult.parseRequired(
    transform: (kotlinx.serialization.json.JsonElement) -> T?,
): WeiboResult<T> =
    when (val result = parse(transform)) {
        is WeiboResult.Success -> result.value?.let { WeiboResult.Success(it) } ?: unrecognizedResponse()
        is WeiboResult.Failure -> result
    }

private class AjaxStatusManagement(
    private val transport: AjaxTransport,
    loopbackOrigin: String?,
) : WeiboStatusManagement {
    private val payloads = WeiboPayloads(loopbackOrigin)
    private val social = SocialPayloads(loopbackOrigin)

    override suspend fun statusReposts(
        statusId: String,
        page: Int,
    ): WeiboResult<FeedPage> =
        if (transport.online) {
            transport
                .get(
                    "statuses/repostTimeline",
                    "id" to statusId,
                    "page" to page.toString(),
                    "moduleID" to "feed",
                    "type" to "feed",
                ).parse(payloads::feed)
        } else {
            transport.get("statuses/repostTimeline", "id" to statusId, "page" to page.toString()).parse(payloads::feed)
        }

    override suspend fun statusLikes(
        statusId: String,
        page: Int,
    ): WeiboResult<UserPage> =
        if (transport.online) {
            transport
                .get(
                    "statuses/likeShow",
                    "id" to statusId,
                    "attitude_type" to "0",
                    "attitude_enable" to "1",
                    "page" to page.toString(),
                    "count" to GROUP_PAGE_SIZE.toString(),
                ).parse(social::users)
        } else {
            transport.get("attitudes/show", "id" to statusId, "page" to page.toString()).parse(social::users)
        }

    override suspend fun statusEditHistory(statusId: String): WeiboResult<List<StatusEditRevision>> =
        transport.get("statuses/editHistory", "id" to statusId).parse(social::revisions)

    override suspend fun fastRepost(statusId: String): WeiboWriteResult =
        payloads.writeResult(transport.jsonPost("statuses/repost", "id" to statusId, "status" to "转发微博"))

    override suspend fun deleteStatus(statusId: String): WeiboWriteResult =
        payloads.writeResult(transport.jsonPost("statuses/destroy", "id" to statusId))

    override suspend fun setStatusVisibility(
        statusId: String,
        visibility: PostVisibility,
    ): WeiboWriteResult =
        payloads.writeResult(
            transport.jsonPost(
                "statuses/modifyVisible",
                "id" to statusId,
                "visible" to visibility.apiValue,
            ),
        )
}

private class AjaxSocialDiscovery(
    private val transport: AjaxTransport,
    loopbackOrigin: String?,
) : WeiboSocialDiscovery {
    private val payloads = WeiboPayloads(loopbackOrigin)
    private val social = SocialPayloads(loopbackOrigin)

    override suspend fun hotFeed(
        page: Int,
        maxId: String?,
    ): WeiboResult<FeedPage> =
        if (transport.online) {
            transport
                .get(
                    HOT_TIMELINE,
                    "group_id" to DISCOVER_HOT_GROUP_ID,
                    "containerid" to DISCOVER_HOT_GROUP_ID,
                    "extparam" to CHANNEL_EXT_PARAM,
                    "refresh" to if (page <= 1) "4" else "2",
                    "count" to GROUP_PAGE_SIZE.toString(),
                    "max_id" to (maxId ?: (page - 1).takeIf { it > 0 }?.toString()),
                ).parse(payloads::feed)
        } else {
            transport.get("feed/discoverHot", "page" to page.toString(), "max_id" to maxId).parse(payloads::feed)
        }

    override suspend fun searchUsers(
        query: String,
        page: Int,
    ): WeiboResult<UserPage> =
        if (transport.online) {
            val response = transport.searchWebPage(query, page, users = true)
            if (page == 1 && response is ApiResult.Failure && response.stage == FailureStage.Schema) {
                val nickname = query.removePrefix("@")
                transport.get("profile/info", "screen_name" to nickname).parseRequired { body ->
                    payloads.userProfile(body)?.takeIf { it.name == nickname }?.let { UserPage(listOf(it), null) }
                }
            } else {
                response.parse(social::users)
            }
        } else {
            transport.get("search/users", "q" to query, "page" to page.toString()).parse(social::users)
        }

    override suspend fun mentionSuggestions(query: String): WeiboResult<List<Author>> =
        transport.get("search/suggestions/at_users", "q" to query).parse(social::mentions)

    override suspend fun userLikedStatuses(
        uid: String,
        page: Int,
    ): WeiboResult<FeedPage> =
        transport
            .get(
                "statuses/likelist",
                "uid" to uid,
                "relate" to "fans",
                "page" to page.toString(),
                refererOverride = "https://weibo.com/page/like/$uid",
            ).parseRequired(payloads::likedPage)

    override suspend fun searchUserStatuses(
        uid: String,
        query: String,
        page: Int,
    ): WeiboResult<FeedPage> =
        transport.get("profile/searchblog", "uid" to uid, "q" to query, "page" to page.toString()).parse(payloads::feed)
}

private class AjaxSocialGraph(
    private val transport: AjaxTransport,
    loopbackOrigin: String?,
) : WeiboSocialGraph {
    private val payloads = WeiboPayloads(loopbackOrigin)
    private val social = SocialPayloads(loopbackOrigin)

    override suspend fun userFriends(
        uid: String,
        page: Int,
    ): WeiboResult<UserPage> =
        transport.get("friendships/friends", "uid" to uid, "page" to page.toString()).parse(social::users)

    override suspend fun userFollowers(
        uid: String,
        page: Int,
    ): WeiboResult<UserPage> =
        if (transport.online) {
            transport
                .get(
                    "friendships/friends",
                    "uid" to uid,
                    "relate" to "fans",
                    "type" to "fans",
                    "count" to GROUP_PAGE_SIZE.toString(),
                    "page" to page.toString(),
                ).parse(social::users)
        } else {
            transport.get("friendships/followers", "uid" to uid, "page" to page.toString()).parse(social::users)
        }

    override suspend fun setSpecialFollow(
        uid: String,
        enabled: Boolean,
    ): WeiboWriteResult =
        payloads.writeResult(
            transport.jsonPost(
                "friendships/special",
                "uid" to uid,
                "special" to if (enabled) "1" else "0",
            ),
        )

    override suspend fun setBlockUser(
        uid: String,
        blocked: Boolean,
    ): WeiboWriteResult =
        payloads.writeResult(transport.jsonPost(if (blocked) "blocks/create" else "blocks/destroy", "uid" to uid))

    override suspend fun blockedUsers(page: Int): WeiboResult<UserPage> =
        if (transport.online) {
            transport.get("setting/getFilteredUsers", "page" to page.toString()).parse(social::users)
        } else {
            transport.get("blocks/blocking", "page" to page.toString()).parse(social::users)
        }

    override suspend fun createFriendGroup(name: String): WeiboResult<FeedGroup> =
        transport.jsonPost("friendships/groups/create", "name" to name).parseRequired(::group)

    override suspend fun renameFriendGroup(
        groupId: String,
        name: String,
    ): WeiboWriteResult =
        payloads.writeResult(transport.jsonPost("friendships/groups/update", "list_id" to groupId, "name" to name))

    override suspend fun deleteFriendGroup(groupId: String): WeiboWriteResult =
        payloads.writeResult(transport.jsonPost("friendships/groups/destroy", "list_id" to groupId))

    override suspend fun updateGroupMember(
        groupId: String,
        uid: String,
        add: Boolean,
    ): WeiboWriteResult =
        payloads.writeResult(
            transport.jsonPost(
                if (add) "friendships/groups/members/add" else "friendships/groups/members/destroy",
                "list_id" to groupId,
                "uid" to uid,
            ),
        )
}

private const val DISCOVER_HOT_GROUP_ID = "102803"

private val MessageCategory.route: String
    get() =
        when (this) {
            MessageCategory.Comments -> "comments/to_me"
            MessageCategory.Mentions -> "statuses/mentions"
            MessageCategory.Likes -> "attitudes/to_me"
            MessageCategory.DirectMessages -> error("Direct messages use conversations")
        }

private val MessageCategory.onlineRoutes: List<String>
    get() =
        when (this) {
            MessageCategory.Comments -> listOf("message/cmt", "comments/toMe", "message/myCmt")
            MessageCategory.Mentions -> listOf("statuses/mentions")
            MessageCategory.Likes -> listOf("message/attitudes", "attitudes/to_me")
            MessageCategory.DirectMessages -> error("Direct messages use conversations")
        }

internal fun ApiResult.isEmptyOnlineInbox(): Boolean =
    this is ApiResult.Failure &&
        status == java.net.HttpURLConnection.HTTP_OK &&
        stage == FailureStage.Business &&
        (reason.contains("这里还没有内容") || reason.contains("暂无"))

private val MessageCategory.onlineReferer: String?
    get() =
        when (this) {
            MessageCategory.Comments -> "https://weibo.com/comment/inbox"
            MessageCategory.Mentions -> "https://weibo.com/at/weibo"
            MessageCategory.Likes -> "https://weibo.com/like/inbox"
            MessageCategory.DirectMessages -> null
        }
