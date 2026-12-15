package com.weiboreopen.core

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class InteractionKey(
    val statusId: String,
    val action: WriteAction,
)

internal class PostInteractions(
    private val api: WeiboAjaxClient,
    private val payloads: WeiboPayloads,
    private val store: suspend (Status, WriteAction, Boolean) -> Unit,
) {
    private val writes = Mutex()
    val optimistic = MutableStateFlow(emptyMap<InteractionKey, Boolean>())

    suspend fun set(
        post: Status,
        action: WriteAction,
        enabled: Boolean,
    ): WeiboWriteResult =
        withContext(Dispatchers.IO) {
            writes.withLock {
                val key = InteractionKey(post.id, action)
                optimistic.update { it + (key to enabled) }
                try {
                    val result = payloads.writeResult(api.write(post.id, action, enabled))
                    if (result.success) store(post, action, enabled)
                    result
                } finally {
                    optimistic.update { it - key }
                }
            }
        }
}

internal fun Map<InteractionKey, Boolean>.applyTo(post: Status): Status =
    WriteAction.entries
        .fold(post) { value, action ->
            get(InteractionKey(post.id, action))?.let { value.withInteraction(action, it) } ?: value
        }.let { it.copy(repost = post.repost?.let(::applyTo)) }

internal fun Status.withInteraction(
    action: WriteAction,
    enabled: Boolean,
): Status =
    when (action) {
        WriteAction.Favorite -> copy(details = details.copy(favorited = enabled))
        WriteAction.Like -> {
            val delta =
                when {
                    details.liked == enabled -> 0
                    enabled -> 1
                    else -> -1
                }
            copy(
                details = details.copy(liked = enabled),
                attitudesCount = (attitudesCount.toLong() + delta).coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
            )
        }
    }

internal suspend fun WeiboDatabase.saveInteraction(
    post: Status,
    action: WriteAction,
    enabled: Boolean,
) {
    withTransaction {
        val dao = feed()
        val current = timelineRows().readStatus(post.id)?.toStatus()?.takeIf { it.author.id.isNotBlank() } ?: post
        dao.putStatuses(listOf(current.withInteraction(action, enabled).toEntity()))
    }
}
