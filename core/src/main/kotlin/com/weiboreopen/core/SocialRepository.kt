package com.weiboreopen.core

interface WeiboSocial :
    WeiboMessages,
    WeiboStatusManagement,
    WeiboSocialDiscovery,
    WeiboSocialGraph

interface WeiboMessages {
    suspend fun unreadSummary(): WeiboResult<UnreadSummary>

    suspend fun notifications(
        category: MessageCategory,
        cursor: String? = null,
    ): WeiboResult<NotificationPage>

    suspend fun directMessageThreads(): WeiboResult<List<DirectMessageThread>>

    suspend fun directMessageHistory(
        peerUid: String,
        cursor: String? = null,
    ): WeiboResult<List<DirectMessageEntry>>

    suspend fun sendDirectMessage(
        peerUid: String,
        text: String,
    ): WeiboWriteResult

    suspend fun deleteDirectMessageThread(peerUid: String): WeiboWriteResult

    suspend fun deleteDirectMessage(messageId: String): WeiboWriteResult
}

interface WeiboStatusManagement {
    suspend fun statusReposts(
        statusId: String,
        page: Int = 1,
    ): WeiboResult<FeedPage>

    suspend fun statusLikes(
        statusId: String,
        page: Int = 1,
    ): WeiboResult<UserPage>

    suspend fun statusEditHistory(
        statusId: String,
        page: Int = 1,
    ): WeiboResult<EditHistoryPage>

    suspend fun fastRepost(statusId: String): WeiboWriteResult

    suspend fun deleteStatus(statusId: String): WeiboWriteResult

    suspend fun setStatusVisibility(
        statusId: String,
        visibility: PostVisibility,
    ): WeiboWriteResult
}

interface WeiboSocialDiscovery {
    suspend fun hotFeed(
        page: Int = 1,
        maxId: String? = null,
    ): WeiboResult<FeedPage>

    suspend fun searchUsers(
        query: String,
        page: Int = 1,
    ): WeiboResult<UserPage>

    suspend fun mentionSuggestions(query: String): WeiboResult<List<Author>>

    suspend fun userLikedStatuses(
        uid: String,
        page: Int = 1,
    ): WeiboResult<FeedPage>

    suspend fun searchUserStatuses(
        uid: String,
        query: String,
        page: Int = 1,
    ): WeiboResult<FeedPage>
}

interface WeiboSocialGraph {
    suspend fun userFriends(
        uid: String,
        page: Int = 1,
    ): WeiboResult<UserPage>

    suspend fun userFollowers(
        uid: String,
        page: Int = 1,
    ): WeiboResult<UserPage>

    suspend fun setSpecialFollow(
        uid: String,
        enabled: Boolean,
    ): WeiboWriteResult

    suspend fun setBlockUser(
        uid: String,
        blocked: Boolean,
    ): WeiboWriteResult

    suspend fun blockedUsers(page: Int = 1): WeiboResult<UserPage>

    suspend fun createFriendGroup(name: String): WeiboResult<FeedGroup>

    suspend fun renameFriendGroup(
        groupId: String,
        name: String,
    ): WeiboWriteResult

    suspend fun deleteFriendGroup(groupId: String): WeiboWriteResult

    suspend fun updateGroupMember(
        groupId: String,
        uid: String,
        add: Boolean,
    ): WeiboWriteResult
}

internal class SocialRepository(
    api: WeiboAjaxClient,
) : WeiboSocial by api
