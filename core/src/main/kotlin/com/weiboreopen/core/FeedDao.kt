package com.weiboreopen.core

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FeedDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putStatuses(statuses: List<StatusEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putEntries(entries: List<FeedEntryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putGap(gap: FeedGapEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAnchor(anchor: ReadAnchorEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putEmojis(emojis: List<EmojiEntity>)

    @Query(
        "SELECT StatusEntity.* FROM StatusEntity JOIN FeedEntryEntity ON id = statusId " +
            "WHERE feedKey = :feedKey ORDER BY idLong DESC, statusId DESC",
    )
    suspend fun readFeed(feedKey: String): List<StatusEntity>

    @Query("SELECT * FROM FeedGapEntity WHERE feedKey = :feedKey")
    suspend fun readGaps(feedKey: String): List<FeedGapEntity>

    @Query("SELECT * FROM ReadAnchorEntity WHERE feedKey = :feedKey")
    suspend fun readAnchor(feedKey: String): ReadAnchorEntity?

    @Query("SELECT * FROM EmojiEntity")
    suspend fun readEmojis(): List<EmojiEntity>
}

@Dao
interface TimelineRowsDao {
    @Query(FEED_QUERY)
    fun observeFeed(feedKey: String): Flow<List<StatusEntity>>

    @Query("SELECT * FROM StatusEntity WHERE id = :id")
    suspend fun readStatus(id: String): StatusEntity?

    @Query("SELECT * FROM StatusEntity WHERE id = :id")
    fun observeStatus(id: String): Flow<StatusEntity?>

    @Query("SELECT * FROM FeedEntryEntity WHERE feedKey = :feedKey ORDER BY idLong DESC, statusId DESC")
    fun observeEntries(feedKey: String): Flow<List<FeedEntryEntity>>

    @Query("DELETE FROM FeedEntryEntity WHERE feedKey = :feedKey AND statusId = :statusId")
    suspend fun deleteEntry(
        feedKey: String,
        statusId: String,
    )
}

@Dao
interface FeedStateDao {
    @Query("SELECT * FROM FeedGapEntity WHERE feedKey = :feedKey")
    fun observeGaps(feedKey: String): Flow<List<FeedGapEntity>>

    @Query("DELETE FROM FeedGapEntity WHERE feedKey = :feedKey")
    suspend fun clearGaps(feedKey: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putGaps(gaps: List<FeedGapEntity>)

    @Query("SELECT * FROM ReadAnchorEntity WHERE feedKey = :feedKey")
    fun observeAnchor(feedKey: String): Flow<ReadAnchorEntity?>

    @Query("DELETE FROM ReadAnchorEntity WHERE feedKey = :feedKey")
    suspend fun deleteAnchor(feedKey: String)

    @Query("SELECT * FROM EmojiEntity")
    fun observeEmojis(): Flow<List<EmojiEntity>>

    @Query("DELETE FROM EmojiEntity WHERE shortcode = :shortcode")
    suspend fun deleteEmoji(shortcode: String)

    @Query("UPDATE FeedPreferenceEntity SET sortOrder = :sortOrder WHERE feedKey LIKE 'group:%'")
    suspend fun updateGroupSortOrder(sortOrder: String)

    @Query("SELECT * FROM FeedPreferenceEntity WHERE feedKey = :feedKey")
    suspend fun readPreference(feedKey: String): FeedPreferenceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPreference(preference: FeedPreferenceEntity)
}

@Dao
interface MuteRuleDao {
    @Query("SELECT * FROM MuteRuleEntity ORDER BY createdAtMs, id")
    fun observeMuteRules(): Flow<List<MuteRuleEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMuteRule(rule: MuteRuleEntity)

    @Query("UPDATE MuteRuleEntity SET enabled = :enabled WHERE id = :id")
    suspend fun setMuteRuleEnabled(
        id: String,
        enabled: Boolean,
    )

    @Query("DELETE FROM MuteRuleEntity WHERE id = :id")
    suspend fun deleteMuteRule(id: String)
}

@Dao
interface DraftDao {
    @Query("SELECT * FROM DraftEntity WHERE id = :id")
    suspend fun readDraft(id: String): DraftEntity?

    @Query("SELECT * FROM DraftEntity WHERE id = :id")
    fun observeDraft(id: String): Flow<DraftEntity?>

    @Query("SELECT * FROM DraftEntity ORDER BY updatedAtMs DESC")
    fun observeDrafts(): Flow<List<DraftEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putDraft(draft: DraftEntity)

    @Query("DELETE FROM DraftEntity WHERE id = :id")
    suspend fun deleteDraft(id: String)
}

@Dao
interface BrowseHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: BrowseHistoryEntity)

    @Query("SELECT * FROM BrowseHistoryEntity ORDER BY viewedAtMs DESC, statusId DESC LIMIT :limit")
    fun observeHistory(limit: Int = 300): Flow<List<BrowseHistoryEntity>>

    @Query("SELECT statusId FROM BrowseHistoryEntity")
    fun observeReadIds(): Flow<List<String>>

    @Query(
        "DELETE FROM BrowseHistoryEntity WHERE statusId NOT IN " +
            "(SELECT statusId FROM BrowseHistoryEntity ORDER BY viewedAtMs DESC, statusId DESC LIMIT :keep)",
    )
    suspend fun prune(keep: Int = 300)

    @Query("DELETE FROM BrowseHistoryEntity WHERE statusId = :statusId")
    suspend fun delete(statusId: String)

    @Query("DELETE FROM BrowseHistoryEntity")
    suspend fun clear()
}

@Dao
interface SearchHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SearchHistoryEntity)

    @Query("SELECT * FROM SearchHistoryEntity ORDER BY searchedAtMs DESC, query DESC LIMIT :limit")
    fun observeRecent(limit: Int = 30): Flow<List<SearchHistoryEntity>>

    @Query("DELETE FROM SearchHistoryEntity WHERE query = :query")
    suspend fun delete(query: String)

    @Query("DELETE FROM SearchHistoryEntity")
    suspend fun clear()
}

private const val FEED_QUERY =
    "SELECT StatusEntity.* FROM StatusEntity JOIN FeedEntryEntity ON id = statusId " +
        "WHERE feedKey = :feedKey ORDER BY idLong DESC, statusId DESC"
