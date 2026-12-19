package com.weiboreopen.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

const val WEIBO_HOME = "https://weibo.com/"
internal const val FRIENDS_TIMELINE = "feed/friendstimeline"
internal const val GROUPS_TIMELINE = "feed/groupstimeline"
internal const val HOT_TIMELINE = "feed/hottimeline"
internal const val CHANNEL_GROUP_TYPE = "8888"
internal const val CHANNEL_EXT_PARAM = "discover|new_feed"
internal const val GROUP_PAGE_SIZE = 25
internal val friendGroupTypes = setOf("20", "9", "10")
private const val GROUP_PREFIX_LENGTH = 5
private const val REAL_WEIBO_GROUP_ID_MIN_LENGTH = 10
private val friendFilterGroupPrefixes = setOf("11000", "11001", "11002")
private const val ALL_FOLLOWED_GROUP_PREFIX = "10001"

internal fun safeGroupApiPath(path: String?): String? =
    path?.removePrefix("/")?.removePrefix("ajax/")?.takeIf { it in groupPaths }

private val groupPaths = setOf(FRIENDS_TIMELINE, GROUPS_TIMELINE, HOT_TIMELINE)

const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

internal val WeiboJson =
    Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

sealed interface ApiResult {
    val status: Int?
    val elapsedMs: Long

    data class Success(
        override val status: Int,
        override val elapsedMs: Long,
        val payload: JsonElement,
    ) : ApiResult

    data class SessionChallenge(
        override val status: Int?,
        override val elapsedMs: Long,
    ) : ApiResult

    data class Failure(
        override val status: Int?,
        override val elapsedMs: Long,
        val reason: String,
        val stage: FailureStage = FailureStage.Unknown,
    ) : ApiResult
}

enum class FailureStage { Network, Http, Business, Response, Schema, Unknown }

enum class WriteAction(
    val addPath: String,
    val removePath: String,
) {
    Favorite("createFavorites", "destoryFavorites"),
    Like("setLike", "cancelLike"),
}

class WeiboAjaxClient private constructor(
    private val transport: AjaxTransport,
    val loopbackOrigin: String?,
) : WeiboReadEndpoints by AjaxReads(transport),
    WeiboWriteEndpoints by AjaxWrites(transport),
    WeiboSocialEndpoints by AjaxSocial(transport, loopbackOrigin) {
    constructor(
        baseUrl: String,
        session: Session? = null,
        allowLoopback: Boolean = false,
        initialChallenge: ApiResult.SessionChallenge? = null,
    ) : this(
        AjaxTransport(baseUrl, session, allowLoopback, initialChallenge),
        baseUrl.trimEnd('/').takeIf { allowLoopback },
    )

    suspend fun friends(
        listId: String? = null,
        maxId: String? = null,
        sinceId: String? = null,
        count: Int = GROUP_PAGE_SIZE,
        fid: String? = null,
    ) = transport.get(
        FRIENDS_TIMELINE,
        "list_id" to listId,
        "fid" to fid,
        "refresh" to listId?.let { "4" },
        "max_id" to maxId,
        "since_id" to sinceId,
        "count" to count.toString(),
    )

    val sessionChallenge get() = transport.sessionChallenge

    suspend fun groups() = transport.get("feed/allGroups", "is_new_segment" to "1", "fetch_hot" to "1")

    suspend fun group(
        listId: String,
        maxId: String? = null,
    ) = transport.get(
        GROUPS_TIMELINE,
        "list_id" to listId,
        "refresh" to "4",
        "fast_refresh" to "1",
        "count" to GROUP_PAGE_SIZE.toString(),
        "max_id" to maxId,
    )

    suspend fun groupTimeline(
        group: FeedGroup,
        maxId: String? = null,
    ): ApiResult {
        val prefix = group.id.take(GROUP_PREFIX_LENGTH)
        val filterFriend = prefix in friendFilterGroupPrefixes
        val realWeiboGroup = group.id.length >= REAL_WEIBO_GROUP_ID_MIN_LENGTH
        val path =
            when {
                group.type == CHANNEL_GROUP_TYPE -> HOT_TIMELINE
                filterFriend || prefix == ALL_FOLLOWED_GROUP_PREFIX -> FRIENDS_TIMELINE
                realWeiboGroup -> GROUPS_TIMELINE
                safeGroupApiPath(group.apiPath) != null -> requireNotNull(safeGroupApiPath(group.apiPath))
                else -> GROUPS_TIMELINE
            }
        return when (path) {
            FRIENDS_TIMELINE ->
                friends(
                    listId = group.id,
                    maxId = maxId,
                    count = GROUP_PAGE_SIZE,
                    fid = group.id.takeIf { filterFriend },
                )
            HOT_TIMELINE ->
                group.containerId
                    ?.takeUnless(String::isBlank)
                    ?.let { hotTimeline(group.id, it, maxId) }
                    ?: ApiResult.Failure(null, 0, "缺少频道容器标识")
            else -> group(group.id, maxId)
        }
    }

    suspend fun show(id: String) = transport.get("statuses/show", "id" to id)

    suspend fun longText(id: String) = transport.get("statuses/longtext", "id" to id)

    suspend fun comments(
        id: String,
        uid: String,
        replyTo: String? = null,
        maxId: String? = null,
        order: CommentOrder = CommentOrder.Hot,
        anchorId: String? = null,
    ): ApiResult {
        val targetAnchor = anchorId?.takeIf { replyTo != null && it.isNotBlank() }
        return transport.get(
            "statuses/buildComments",
            "id" to (replyTo ?: id),
            "uid" to uid,
            "flow" to order.flow,
            "is_reload" to "1",
            "is_show_bulletin" to "2",
            "is_mix" to if (targetAnchor != null) "1" else "0",
            "count" to "20",
            "fetch_level" to if (replyTo == null) "0" else "1",
            "max_id" to maxId,
            "anchor_id" to targetAnchor,
        )
    }

    suspend fun emoji() = transport.get("statuses/config")

    suspend fun write(
        id: String,
        action: WriteAction,
        enabled: Boolean,
    ): ApiResult {
        val path = if (enabled) action.addPath else action.removePath
        return transport.jsonPost("statuses/$path", "id" to id)
    }

    internal companion object {
        fun forOnlineLoopbackTest(
            baseUrl: String,
            session: Session?,
            webImBaseUrl: String = "${baseUrl.trimEnd('/')}/webim/2/direct_messages/",
            initialChallenge: ApiResult.SessionChallenge? = null,
            minIntervalMs: Long = 0L,
        ): WeiboAjaxClient =
            WeiboAjaxClient(
                AjaxTransport.forOnlineLoopbackTest(baseUrl, session, webImBaseUrl, initialChallenge, minIntervalMs),
                loopbackOrigin = null,
            )
    }
}
