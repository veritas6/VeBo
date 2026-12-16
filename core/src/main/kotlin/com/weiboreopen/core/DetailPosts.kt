package com.weiboreopen.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap

internal interface DetailCache {
    suspend fun read(id: String): Status?

    /** Transform the latest row inside the write transaction. A null result rejects a stale response. */
    suspend fun update(
        preview: Status,
        transform: (Status?) -> Status?,
    ): Status?
}

internal fun Status.detailRows(
    current: Status?,
    preview: Status,
): List<StatusEntity> {
    val excerpt = current?.takeIf { samePost(it) && it.editCount == editCount } ?: preview
    return rowsWithExcerpt(excerpt)
}

internal class DetailPosts(
    private val api: WeiboAjaxClient,
    private val payloads: WeiboPayloads,
    private val cache: DetailCache,
    private val rememberEmojis: suspend (JsonElement) -> Unit,
) : WeiboPostDetails {
    private data class Revision(
        val id: String,
        val mblogId: String,
        val author: String,
        val edit: Int,
    )

    private val pending = ConcurrentHashMap<Revision, CompletableDeferred<WeiboResult<Status>?>>()

    override suspend fun cachedExpandedPost(post: Status): Status? =
        if (post.canExpand) post.cachedBody(cache.read(post.id)) else null

    private val Status.canExpand: Boolean
        get() = details.isLongText && !isDeleted && id.isNotBlank() && mblogId.isNotBlank()

    private fun Status.cachedBody(current: Status?): Status? =
        takeIf { it.canUpdate(current) }?.withCachedLongText(current)?.takeIf { it.hasFullText }

    private fun Status.canUpdate(current: Status?): Boolean =
        current == null || (samePost(current) && editCount >= current.editCount && !current.isDeleted)

    override suspend fun expandedPost(post: Status): WeiboResult<Status> =
        if (post.canExpand) sharedExpansion(post) else unrecognizedResponse()

    private suspend fun sharedExpansion(post: Status): WeiboResult<Status> {
        val key = Revision(post.id, post.mblogId, post.author.id, post.editCount)
        val mine = CompletableDeferred<WeiboResult<Status>?>()
        while (true) {
            currentCoroutineContext().ensureActive()
            val active = pending.putIfAbsent(key, mine) ?: break
            active.await()?.let { return it }
        }
        return try {
            expand(post).also { mine.complete(it) }
        } finally {
            pending.remove(key, mine)
            // A cancelled route must not cancel a different screen waiting for the same body.
            mine.complete(null)
        }
    }

    private suspend fun expand(post: Status): WeiboResult<Status> {
        val current = cache.read(post.id)
        val cached = post.cachedBody(current)
        return when {
            cached != null -> WeiboResult.Success(cached)
            !post.canUpdate(current) -> unrecognizedResponse()
            else -> fetchBody(post)
        }
    }

    private suspend fun fetchBody(post: Status): WeiboResult<Status> {
        val response = api.longText(post.mblogId)
        if (response !is ApiResult.Success) return WeiboResult.Failure(response)
        val full = withContext(Dispatchers.Default) { parseBody(post, response.payload) }
        return if (full == null) unrecognizedResponse() else saveBody(post, full, response)
    }

    private suspend fun saveBody(
        post: Status,
        full: Status,
        response: ApiResult.Success,
    ): WeiboResult<Status> {
        rememberEmojis(response.payload)
        val saved =
            cache.update(post) { latest ->
                when {
                    !post.canUpdate(latest) -> null
                    latest?.editCount == post.editCount && latest.details.isLongText -> latest.withCachedLongText(full)
                    else -> full
                }
            }
        return saved?.let { WeiboResult.Success(it) } ?: unrecognizedResponse()
    }

    private fun parseBody(
        post: Status,
        payload: JsonElement,
    ): Status? {
        val fields = payload.content.fields
        val body = fields["longTextContent"] as? JsonPrimitive
        val valid =
            body?.isString == true &&
                body.content.isNotBlank() &&
                fields.flag("truncated") != true &&
                fields.flag("deleted") != true &&
                fields.matches(post) &&
                (payload.content === payload || payload.fields.matches(post))
        return if (valid) payloads.expandLongText(post, payload) else null
    }

    private fun Map<String, JsonElement>.matches(post: Status): Boolean =
        listOf("idstr", "id", "mid").all { text(it) == null || text(it) == post.id } &&
            listOf("mblogid", "bid").all { text(it) == null || text(it) == post.mblogId } &&
            ("edit_count" !in this || text("edit_count")?.toIntOrNull() == post.editCount) &&
            (post.author.id.isBlank() || this["user"].fields.matchesAuthor(post.author.id))

    private fun Map<String, JsonElement>.matchesAuthor(id: String): Boolean =
        listOf("idstr", "id").all { text(it) == null || text(it) == id }

    /** Publish known long text first. A slow show request only delays the metadata refresh. */
    override fun detailUpdates(post: Status): Flow<WeiboResult<Status>> =
        flow {
            val first = if (post.details.isLongText) expandedPost(post) else null
            if (first != null) emit(first)
            if (first is WeiboResult.Failure && first.result is ApiResult.SessionChallenge) return@flow
            val current = (first as? WeiboResult.Success)?.value ?: post
            val refreshed = show(post.mblogId, current)
            val shown = (refreshed as? WeiboResult.Success)?.value
            when {
                shown == null -> emit(refreshed)
                !shown.details.isLongText || shown.hasFullText -> emit(refreshed)
                first is WeiboResult.Failure && shown.editCount == post.editCount -> Unit
                else -> {
                    emit(refreshed)
                    emit(expandedPost(shown))
                }
            }
        }

    suspend fun detail(
        id: String,
        cacheId: String,
    ): WeiboResult<Status> {
        val shown = show(id, null)
        val post = (shown as? WeiboResult.Success)?.value
        val result = if (post?.details?.isLongText == true && !post.hasFullText) expandedPost(post) else shown
        val failure = (result as? WeiboResult.Failure)?.result as? ApiResult.Failure
        return if (failure != null && failure.status == null) {
            val key = post?.id ?: cacheId
            val cached = cache.read(key) ?: id.takeIf { it != key }?.let { cache.read(it) }
            cached?.takeIf { it.id == id || it.mblogId == id }?.let { WeiboResult.Success(it) } ?: result
        } else {
            result
        }
    }

    private suspend fun show(
        id: String,
        previous: Status?,
    ): WeiboResult<Status> {
        val response = api.show(id)
        if (response !is ApiResult.Success) return WeiboResult.Failure(response)
        val post = withContext(Dispatchers.Default) { payloads.status(response.payload) }
        return if (post == null || id !in listOf(post.id, post.mblogId) || !post.canUpdate(previous)) {
            unrecognizedResponse()
        } else {
            rememberEmojis(response.payload)
            saveShown(post, previous)
        }
    }

    private suspend fun saveShown(
        post: Status,
        previous: Status?,
    ): WeiboResult<Status> {
        val saved =
            cache.update(post) { latest ->
                val body = latest?.takeIf { it.hasFullText && it.editCount == post.editCount } ?: previous ?: latest
                if (post.canUpdate(latest)) post.refreshedWith(body) else null
            }
        return saved?.let { WeiboResult.Success(it) } ?: unrecognizedResponse()
    }

    private fun Status.refreshedWith(current: Status?): Status =
        if (current?.hasFullText == true && current.editCount == editCount && !isDeleted) {
            copy(details = details.copy(isLongText = true)).withCachedLongText(current)
        } else {
            withPreviousArticle(current)
        }
}
