package com.weiboreopen.core

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.time.Instant

@Entity
data class MessageCacheEntity(
    @PrimaryKey val cacheKey: String,
    val payloadJson: String,
    val updatedAtMs: Long,
)

@Dao
interface MessageCacheDao {
    @Query("SELECT * FROM MessageCacheEntity WHERE cacheKey = :cacheKey LIMIT 1")
    suspend fun read(cacheKey: String): MessageCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: MessageCacheEntity)

    @Query("DELETE FROM MessageCacheEntity WHERE cacheKey = :cacheKey")
    suspend fun delete(cacheKey: String)

    @Query("DELETE FROM MessageCacheEntity")
    suspend fun clear()
}

interface WeiboMessageCache {
    suspend fun cachedNotifications(category: MessageCategory): NotificationPage?

    suspend fun saveCachedNotifications(
        category: MessageCategory,
        page: NotificationPage,
    )

    suspend fun cachedDirectMessageThreads(): List<DirectMessageThread>?

    suspend fun saveCachedDirectMessageThreads(threads: List<DirectMessageThread>)

    suspend fun cachedDirectMessageHistory(peerUid: String): List<DirectMessageEntry>?

    suspend fun saveCachedDirectMessageHistory(
        peerUid: String,
        entries: List<DirectMessageEntry>,
    )

    suspend fun deleteCachedDirectMessageHistory(peerUid: String)
}

internal class LocalMessageCache(
    private val dao: MessageCacheDao,
) : WeiboMessageCache {
    override suspend fun cachedNotifications(category: MessageCategory): NotificationPage? =
        if (category == MessageCategory.DirectMessages) {
            null
        } else {
            readJson<CachedNotificationPage>(notificationKey(category))?.toDomain()
        }

    override suspend fun saveCachedNotifications(
        category: MessageCategory,
        page: NotificationPage,
    ) {
        if (category == MessageCategory.DirectMessages) return
        val capped = page.copy(items = page.items.take(MAX_CACHED_ITEMS))
        writeJson(notificationKey(category), capped.toCached())
    }

    override suspend fun cachedDirectMessageThreads(): List<DirectMessageThread>? =
        readJson<CachedThreadList>(THREADS_KEY)?.items?.map(CachedThread::toDomain)

    override suspend fun saveCachedDirectMessageThreads(threads: List<DirectMessageThread>) {
        writeJson(THREADS_KEY, CachedThreadList(threads.take(MAX_CACHED_ITEMS).map(DirectMessageThread::toCached)))
    }

    override suspend fun cachedDirectMessageHistory(peerUid: String): List<DirectMessageEntry>? =
        peerUid.takeIf(String::isNotBlank)?.let { uid ->
            readJson<CachedDirectMessageList>(chatKey(uid))?.items?.map(CachedDirectMessage::toDomain)
        }

    override suspend fun saveCachedDirectMessageHistory(
        peerUid: String,
        entries: List<DirectMessageEntry>,
    ) {
        if (peerUid.isBlank()) return
        val capped = entries.takeLast(MAX_CACHED_ITEMS).map(DirectMessageEntry::toCached)
        writeJson(chatKey(peerUid), CachedDirectMessageList(capped))
    }

    override suspend fun deleteCachedDirectMessageHistory(peerUid: String) {
        if (peerUid.isBlank()) return
        withContext(Dispatchers.IO) { dao.delete(chatKey(peerUid)) }
    }

    private suspend inline fun <reified T> readJson(key: String): T? =
        withContext(Dispatchers.IO) {
            val row = dao.read(key) ?: return@withContext null
            try {
                WeiboJson.decodeFromString<T>(row.payloadJson)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

    private suspend inline fun <reified T> writeJson(
        key: String,
        value: T,
    ) = withContext(Dispatchers.IO) {
        dao.upsert(
            MessageCacheEntity(
                cacheKey = key,
                payloadJson = WeiboJson.encodeToString(value),
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private companion object {
        const val MAX_CACHED_ITEMS = 60
        const val THREADS_KEY = "dm:threads"

        fun notificationKey(category: MessageCategory): String = "notif:${category.name}"

        fun chatKey(peerUid: String): String = "dm:chat:$peerUid"
    }
}

@Serializable
private data class CachedNotificationPage(
    val items: List<CachedNotification>,
    val nextCursor: String? = null,
) {
    fun toDomain(): NotificationPage = NotificationPage(items.map(CachedNotification::toDomain), nextCursor)
}

@Serializable
private data class CachedNotification(
    val id: String,
    val category: String,
    val actor: Author,
    val text: String,
    val targetText: String? = null,
    val targetStatusId: String? = null,
    val createdAtMs: Long? = null,
    val picUrl: String? = null,
) {
    fun toDomain(): NotificationItem =
        NotificationItem(
            id = id,
            category = MessageCategory.valueOf(category),
            actor = actor,
            text = text,
            targetText = targetText,
            targetStatusId = targetStatusId,
            createdAt = createdAtMs?.let(Instant::ofEpochMilli),
            picUrl = picUrl,
        )
}

@Serializable
private data class CachedThreadList(
    val items: List<CachedThread>,
)

@Serializable
private data class CachedThread(
    val peer: Author,
    val lastText: String,
    val updatedAtMs: Long? = null,
    val unreadCount: Int = 0,
    val isSubscription: Boolean = false,
    val lastMessageId: String? = null,
) {
    fun toDomain(): DirectMessageThread =
        DirectMessageThread(
            peer = peer,
            lastText = lastText,
            updatedAt = updatedAtMs?.let(Instant::ofEpochMilli),
            unreadCount = unreadCount,
            isSubscription = isSubscription,
            lastMessageId = lastMessageId,
        )
}

@Serializable
private data class CachedDirectMessageList(
    val items: List<CachedDirectMessage>,
)

@Serializable
private data class CachedDirectMessage(
    val id: String,
    val senderId: String,
    val text: String,
    val createdAtMs: Long? = null,
    val fromSelf: Boolean,
) {
    fun toDomain(): DirectMessageEntry =
        DirectMessageEntry(
            id = id,
            senderId = senderId,
            text = text,
            createdAt = createdAtMs?.let(Instant::ofEpochMilli),
            fromSelf = fromSelf,
        )
}

private fun NotificationPage.toCached(): CachedNotificationPage =
    CachedNotificationPage(
        items =
            items.map {
                CachedNotification(
                    id = it.id,
                    category = it.category.name,
                    actor = it.actor,
                    text = it.text,
                    targetText = it.targetText,
                    targetStatusId = it.targetStatusId,
                    createdAtMs = it.createdAt?.toEpochMilli(),
                    picUrl = it.picUrl,
                )
            },
        nextCursor = nextCursor,
    )

private fun DirectMessageThread.toCached(): CachedThread =
    CachedThread(
        peer = peer,
        lastText = lastText,
        updatedAtMs = updatedAt?.toEpochMilli(),
        unreadCount = unreadCount,
        isSubscription = isSubscription,
        lastMessageId = lastMessageId,
    )

private fun DirectMessageEntry.toCached(): CachedDirectMessage =
    CachedDirectMessage(
        id = id,
        senderId = senderId,
        text = text,
        createdAtMs = createdAt?.toEpochMilli(),
        fromSelf = fromSelf,
    )
