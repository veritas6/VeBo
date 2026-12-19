package com.weiboreopen.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

interface WeiboReadEndpoints {
    suspend fun hotTimeline(
        groupId: String,
        containerId: String,
        maxId: String? = null,
    ): ApiResult

    suspend fun refreshVideoUrls(mblogId: String): ApiResult

    suspend fun hotSearch(): ApiResult

    suspend fun search(
        query: String,
        page: Int = 1,
    ): ApiResult

    suspend fun currentUserId(): WeiboResult<String>

    suspend fun userIdByName(name: String): WeiboResult<String>

    suspend fun userProfile(uid: String): ApiResult

    suspend fun userProfileDetail(uid: String): ApiResult

    suspend fun userTimeline(
        uid: String,
        page: Int = 1,
        sinceId: String? = null,
        feature: UserTimelineFilter = UserTimelineFilter.All,
    ): ApiResult

    suspend fun favorites(page: Int = 1): ApiResult
}

internal class AjaxReads(
    private val transport: AjaxTransport,
) : WeiboReadEndpoints {
    override suspend fun hotTimeline(
        groupId: String,
        containerId: String,
        maxId: String?,
    ): ApiResult =
        transport.get(
            HOT_TIMELINE,
            "group_id" to groupId,
            "containerid" to containerId,
            "extparam" to CHANNEL_EXT_PARAM,
            "refresh" to "4",
            "count" to GROUP_PAGE_SIZE.toString(),
            "max_id" to maxId,
        )

    override suspend fun refreshVideoUrls(mblogId: String): ApiResult = transport.get("statuses/show", "id" to mblogId)

    override suspend fun hotSearch() = transport.get("side/hotSearch")

    override suspend fun search(
        query: String,
        page: Int,
    ): ApiResult {
        if (!transport.online) return transport.get("search/all", "q" to query, "page" to page.toString())
        val primary = transport.get("statuses/search", "q" to query, "page" to page.toString())
        val hasPrimaryPosts = primary is ApiResult.Success && WeiboPayloads().search(primary.payload).posts.isNotEmpty()
        return when {
            primary is ApiResult.SessionChallenge || hasPrimaryPosts -> primary
            else -> transport.searchWebPage(query, page)
        }
    }

    override suspend fun currentUserId(): WeiboResult<String> {
        val config = transport.get("config/get")
        val configUid = (config as? ApiResult.Success)?.payload?.let(::extractConfigUid)
        return when {
            config is ApiResult.SessionChallenge -> WeiboResult.Failure(config)
            configUid != null -> WeiboResult.Success(configUid)
            !transport.online ->
                if (config is ApiResult.Success) unrecognizedResponse() else WeiboResult.Failure(config)
            else -> resolveOnlineUserId(config)
        }
    }

    private suspend fun resolveOnlineUserId(fallbackFailure: ApiResult): WeiboResult<String> {
        val groups = transport.get("feed/allGroups", "is_new_segment" to "1", "fetch_hot" to "1")
        val groupsUid = (groups as? ApiResult.Success)?.payload?.let(::extractOwnerUidFromGroups)
        return when {
            groups is ApiResult.SessionChallenge -> WeiboResult.Failure(groups)
            groupsUid != null -> WeiboResult.Success(groupsUid)
            else -> resolveSelfProfileUserId(fallbackFailure)
        }
    }

    private suspend fun resolveSelfProfileUserId(fallbackFailure: ApiResult): WeiboResult<String> {
        val self = transport.get("profile/info", "uid" to "0")
        val selfUid = (self as? ApiResult.Success)?.payload?.let { WeiboPayloads().userProfile(it)?.id }
        return when {
            self is ApiResult.SessionChallenge -> WeiboResult.Failure(self)
            validNumericUid(selfUid) -> WeiboResult.Success(requireNotNull(selfUid))
            fallbackFailure is ApiResult.Success -> unrecognizedResponse()
            else -> WeiboResult.Failure(fallbackFailure)
        }
    }

    override suspend fun userIdByName(name: String): WeiboResult<String> =
        when (val result = transport.get("profile/info", "screen_name" to name)) {
            is ApiResult.Success -> {
                val id = WeiboPayloads().userProfile(result.payload)?.id
                if (id.isNullOrBlank()) unrecognizedResponse() else WeiboResult.Success(id)
            }
            else -> WeiboResult.Failure(result)
        }

    override suspend fun userProfile(uid: String) = transport.get("profile/info", "uid" to uid)

    override suspend fun userProfileDetail(uid: String) = transport.get("profile/detail", "uid" to uid)

    override suspend fun userTimeline(
        uid: String,
        page: Int,
        sinceId: String?,
        feature: UserTimelineFilter,
    ) = transport.get(
        "statuses/mymblog",
        "uid" to uid,
        "page" to page.toString(),
        "feature" to feature.feature,
        "since_id" to sinceId,
    )

    override suspend fun favorites(page: Int) = transport.get("favorites/all_fav", "page" to page.toString())
}

internal fun extractConfigUid(payload: JsonElement): String? {
    val content = payload.content.fields
    val candidates =
        listOf(
            content.text("uid"),
            content["user"].fields.text("idstr"),
            content["user"].fields.text("id"),
            payload.fields.text("uid"),
        )
    return candidates.firstOrNull { !it.isNullOrBlank() && it.all(Char::isDigit) && it != "0" }
}

internal fun extractOwnerUidFromGroups(payload: JsonElement): String? {
    val nodes = collectGroupObjects(payload.content).toList()
    val preferred =
        nodes.firstOrNull { node ->
            node.text("type") in setOf("1", "20", "9") && validNumericUid(node.text("uid"))
        } ?: nodes.firstOrNull { node -> validNumericUid(node.text("uid")) }
    return preferred?.text("uid")
}

private fun collectGroupObjects(value: JsonElement?): Sequence<Map<String, JsonElement>> =
    when (value) {
        is JsonObject -> sequenceOf(value) + collectGroupObjects(value["group"]) + collectGroupObjects(value["groups"])
        else -> value.rows.asSequence().flatMap(::collectGroupObjects)
    }

private fun validNumericUid(value: String?): Boolean =
    !value.isNullOrBlank() && value.all(Char::isDigit) && value != "0"

interface WeiboWriteEndpoints {
    suspend fun setCommentLike(
        id: String,
        enabled: Boolean,
    ): WeiboWriteResult

    suspend fun setFollow(
        uid: String,
        follow: Boolean,
    ): ApiResult

    suspend fun createComment(
        statusId: String,
        text: String,
        isRepost: Boolean = false,
        asJson: Boolean = false,
        picId: String? = null,
    ): ApiResult

    suspend fun replyComment(
        statusId: String,
        commentId: String,
        text: String,
    ): ApiResult

    suspend fun repost(
        statusId: String,
        text: String,
        alsoComment: Boolean = false,
    ): ApiResult

    suspend fun uploadPicture(
        bytes: ByteArray,
        mimeType: String,
    ): ApiResult

    suspend fun publishStatus(
        text: String,
        picIds: List<String> = emptyList(),
        visibility: PostVisibility = PostVisibility.Public,
    ): ApiResult
}

internal class AjaxWrites(
    private val transport: AjaxTransport,
) : WeiboWriteEndpoints {
    override suspend fun setCommentLike(
        id: String,
        enabled: Boolean,
    ): WeiboWriteResult =
        WeiboPayloads().writeResult(
            transport.jsonPost(
                if (enabled) "statuses/updateLike" else "statuses/destroyLike",
                "object_id" to id,
                "object_type" to "comment",
            ),
        )

    override suspend fun setFollow(
        uid: String,
        follow: Boolean,
    ): ApiResult =
        if (follow) {
            transport.jsonPost("friendships/create", "friend_uid" to uid)
        } else {
            // Weibo's web API spells unfollow as "destory" and expects "uid".
            transport.jsonPost("friendships/destory", "uid" to uid)
        }

    override suspend fun createComment(
        statusId: String,
        text: String,
        isRepost: Boolean,
        asJson: Boolean,
        picId: String?,
    ): ApiResult =
        transport.commentPost(
            "comments/create",
            asJson,
            buildList {
                add("id" to statusId)
                add("comment" to text)
                add("is_repost" to if (isRepost) "1" else "0")
                if (!picId.isNullOrBlank()) add("pic_id" to picId)
            },
        )

    override suspend fun replyComment(
        statusId: String,
        commentId: String,
        text: String,
    ): ApiResult =
        transport.commentPost("comments/reply", false, listOf("id" to statusId, "cid" to commentId, "comment" to text))

    override suspend fun repost(
        statusId: String,
        text: String,
        alsoComment: Boolean,
    ): ApiResult =
        if (alsoComment) {
            transport.jsonPost("statuses/repost", "id" to statusId, "status" to text, "is_comment" to "1")
        } else {
            transport.jsonPost("statuses/repost", "id" to statusId, "status" to text)
        }

    override suspend fun uploadPicture(
        bytes: ByteArray,
        mimeType: String,
    ): ApiResult {
        val type = mimeType.toMediaType()
        require(type.type == "image" && bytes.isNotEmpty())
        val body =
            MultipartBody
                .Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("pic", "picture.${type.subtype}", bytes.toRequestBody(type))
                .build()
        return transport.send(transport.url("statuses/uploadPic"), body)
    }

    override suspend fun publishStatus(
        text: String,
        picIds: List<String>,
        visibility: PostVisibility,
    ): ApiResult {
        // Preserve the established public-post request shape; the server's default is public.
        val pics = picIds.joinToString(",")
        return if (visibility == PostVisibility.Public) {
            transport.jsonPost("statuses/update", "status" to text, "pic_id" to pics)
        } else {
            transport.jsonPost("statuses/update", "status" to text, "pic_id" to pics, "visible" to visibility.apiValue)
        }
    }
}
