package com.weiboreopen.core

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement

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

    override suspend fun detail(
        id: String,
        cacheId: String,
    ): WeiboResult<Status> {
        val shown = api.show(id).parseContent(payloads::status)
        val post =
            (shown as? WeiboResult.Success)?.value
                ?: return loadCached(cacheId, id, shown as? WeiboResult.Failure ?: unrecognizedResponse())
        val result =
            if (post.details.isLongText) {
                api.longText(post.mblogId).parseContent { payloads.expandLongText(post, it) }
            } else {
                WeiboResult.Success(post)
            }
        return when (result) {
            is WeiboResult.Success ->
                database.withTransaction {
                    val current = database.timelineRows().readStatus(post.id)?.toStatus()
                    val full = result.value.withCachedLongText(current)
                    if (full != current) {
                        val excerpt = current?.takeIf { it.editCount == full.editCount } ?: post
                        dao.putStatuses(full.rowsWithExcerpt(excerpt))
                    }
                    WeiboResult.Success(full)
                }
            is WeiboResult.Failure -> loadCached(post.id, id, result)
        }
    }

    private suspend fun loadCached(
        cacheId: String,
        fallbackId: String,
        failure: WeiboResult.Failure,
    ): WeiboResult<Status> =
        if (failure.result is ApiResult.Failure && failure.result.status == null) {
            val rows = database.timelineRows()
            val cached =
                rows.readStatus(cacheId)
                    ?: fallbackId.takeIf { it != cacheId }?.let { rows.readStatus(it) }
            cached?.toStatus()?.let { WeiboResult.Success(it) } ?: failure
        } else {
            failure
        }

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
    ): WeiboResult<CommentPage> = api.comments(id, uid, commentId, maxId, order).parseContent(payloads::comments)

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

private fun List<EmojiEntity>.asEmojis(): Map<String, Emoji> = associate { it.shortcode to Emoji(it.shortcode, it.url) }
