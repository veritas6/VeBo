package com.weiboreopen.core

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement

interface WeiboPostDetails {
    suspend fun cachedExpandedPost(post: Status): Status?

    suspend fun expandedPost(post: Status): WeiboResult<Status>

    fun detailUpdates(post: Status): Flow<WeiboResult<Status>>
}

data class ReplyFetchOptions(
    val anchorId: String? = null,
    val rootPictureUrls: List<String> = emptyList(),
)

interface WeiboContent {
    suspend fun detail(
        id: String,
        cacheId: String = id,
    ): WeiboResult<Status>

    suspend fun comments(
        id: String,
        uid: String,
        maxId: String? = null,
        order: CommentOrder = CommentOrder.Hot,
    ): WeiboResult<CommentPage>

    suspend fun replies(
        id: String,
        uid: String,
        commentId: String,
        maxId: String? = null,
        order: CommentOrder = CommentOrder.Hot,
        options: ReplyFetchOptions = ReplyFetchOptions(),
    ): WeiboResult<CommentPage>

    fun observeEmojis(): Flow<Map<String, Emoji>>

    suspend fun emojis(): Map<String, Emoji>

    suspend fun syncEmojis(): WeiboResult<Map<String, Emoji>>

    suspend fun richText(text: String): List<TextSpan>
}

internal class ContentRepository(
    private val api: WeiboAjaxClient,
    private val payloads: WeiboPayloads,
    private val database: WeiboDatabase,
) : WeiboContent {
    private val dao get() = database.feed()

    val posts = DetailPosts(api, payloads, RoomDetailCache(database), ::rememberInlineEmojis)

    override suspend fun detail(
        id: String,
        cacheId: String,
    ): WeiboResult<Status> = posts.detail(id, cacheId)

    override suspend fun comments(
        id: String,
        uid: String,
        maxId: String?,
        order: CommentOrder,
    ): WeiboResult<CommentPage> = api.comments(id, uid, maxId = maxId, order = order).parseContent(payloads::comments)

    override suspend fun replies(
        id: String,
        uid: String,
        commentId: String,
        maxId: String?,
        order: CommentOrder,
        options: ReplyFetchOptions,
    ): WeiboResult<CommentPage> =
        api
            .comments(id, uid, commentId, maxId, order, options.anchorId)
            .parseContent { payloads.replies(it, options.rootPictureUrls) }

    override fun observeEmojis(): Flow<Map<String, Emoji>> = database.feedState().observeEmojis().map { it.asEmojis() }

    override suspend fun emojis(): Map<String, Emoji> = dao.readEmojis().asEmojis()

    override suspend fun syncEmojis(): WeiboResult<Map<String, Emoji>> =
        when (val result = api.emoji().parse(payloads::emojis)) {
            is WeiboResult.Success -> WeiboResult.Success(database.mergeEmojis(result.value.values))
            is WeiboResult.Failure -> result
        }

    override suspend fun richText(text: String): List<TextSpan> = RichText.parse(text, emojis())

    suspend fun rememberInlineEmojis(payload: JsonElement) {
        val found = withContext(Dispatchers.Default) { payloads.inlineEmojis(payload) }
        if (found.isNotEmpty()) dao.putEmojis(found.values.map { EmojiEntity(it.shortcode, it.url) })
    }

    private suspend fun <T> ApiResult.parseContent(transform: (JsonElement) -> T): WeiboResult<T> {
        if (this is ApiResult.Success) rememberInlineEmojis(payload)
        return parse(transform)
    }
}

private class RoomDetailCache(
    private val database: WeiboDatabase,
) : DetailCache {
    override suspend fun read(id: String): Status? =
        withContext(Dispatchers.Default) { database.timelineRows().readStatus(id)?.toStatus() }

    override suspend fun update(
        preview: Status,
        transform: (Status?) -> Status?,
    ): Status? =
        database.withTransaction {
            val current = database.timelineRows().readStatus(preview.id)?.toStatus()
            val next = transform(current) ?: return@withTransaction null
            if (next != current) database.feed().putStatuses(next.detailRows(current, preview))
            next
        }
}

private fun List<EmojiEntity>.asEmojis(): Map<String, Emoji> = associate { it.shortcode to Emoji(it.shortcode, it.url) }
