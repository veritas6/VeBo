package com.weiboreopen.core

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

interface WeiboHistory {
    suspend fun recordBrowseHistory(status: Status)

    fun observeBrowseHistory(): Flow<List<BrowseHistoryItem>>

    fun observeReadStatusIds(): Flow<Set<String>>

    suspend fun deleteBrowseHistory(statusId: String)

    suspend fun clearBrowseHistory()

    suspend fun recordSearchHistory(query: String)

    fun observeSearchHistory(): Flow<List<String>>

    suspend fun deleteSearchHistory(query: String)

    suspend fun clearSearchHistory()
}

internal class LocalHistoryRepository(
    private val database: WeiboDatabase,
) : WeiboHistory {
    override suspend fun recordBrowseHistory(status: Status) {
        val row = BrowseHistoryEntity(status.id, System.currentTimeMillis(), WeiboJson.encodeToString(status))
        database.withTransaction {
            database.browseHistory().upsert(row)
            database.browseHistory().prune()
        }
    }

    override fun observeBrowseHistory(): Flow<List<BrowseHistoryItem>> =
        database
            .browseHistory()
            .observeHistory()
            .map { rows ->
                rows.mapNotNull { row ->
                    runCatching {
                        BrowseHistoryItem(
                            WeiboJson.decodeFromString<Status>(row.statusJson),
                            row.viewedAtMs,
                        )
                    }.getOrNull()
                }
            }.flowOn(Dispatchers.Default)

    override fun observeReadStatusIds(): Flow<Set<String>> =
        database.browseHistory().observeReadIds().map(List<String>::toSet)

    override suspend fun deleteBrowseHistory(statusId: String) = database.browseHistory().delete(statusId)

    override suspend fun clearBrowseHistory() = database.browseHistory().clear()

    override suspend fun recordSearchHistory(query: String) {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            database.searchHistory().upsert(
                SearchHistoryEntity(trimmed, System.currentTimeMillis()),
            )
        }
    }

    override fun observeSearchHistory(): Flow<List<String>> =
        database.searchHistory().observeRecent().map { rows -> rows.map(SearchHistoryEntity::query) }

    override suspend fun deleteSearchHistory(query: String) = database.searchHistory().delete(query.trim())

    override suspend fun clearSearchHistory() = database.searchHistory().clear()
}
