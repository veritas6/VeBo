package com.weiboreopen.core

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.room.ColumnInfo
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction

@Entity
data class StatusEntity(
    @PrimaryKey val id: String,
    val text: String,
    val createdAtMs: Long?,
    val statusJson: String? = null,
)

@Entity(primaryKeys = ["feedKey", "statusId"])
data class FeedEntryEntity(
    val feedKey: String,
    val statusId: String,
    val idLong: Long,
)

@Entity(primaryKeys = ["feedKey", "upperId", "lowerId"])
data class FeedGapEntity(
    val feedKey: String,
    val upperId: String,
    val lowerId: String,
    val nextCursor: String? = null,
    val gapId: String? = null,
)

@Entity
data class ReadAnchorEntity(
    @PrimaryKey val feedKey: String,
    val anchorStatusId: String,
    val anchorOffsetPx: Int,
    @ColumnInfo(defaultValue = "0") val updatedAtMs: Long = 0,
)

@Entity
data class EmojiEntity(
    @PrimaryKey val shortcode: String,
    val url: String,
)

@Entity
data class MuteRuleEntity(
    @PrimaryKey val id: String,
    val type: String,
    val pattern: String,
    val enabled: Boolean,
    val createdAtMs: Long,
)

@Entity
data class DraftEntity(
    @PrimaryKey val id: String,
    val mode: String,
    val targetStatusId: String?,
    val targetCommentId: String?,
    val text: String,
    val updatedAtMs: Long,
    val optionsJson: String? = null,
)

@Entity
data class FeedPreferenceEntity(
    @PrimaryKey val feedKey: String,
    val sortOrder: String,
    val filterAds: Boolean,
    val nextCursor: String? = null,
    @ColumnInfo(defaultValue = "0") val paginationInitialized: Boolean = false,
)

@Entity
data class BrowseHistoryEntity(
    @PrimaryKey val statusId: String,
    val viewedAtMs: Long,
    val statusJson: String,
)

@Entity
data class SearchHistoryEntity(
    @PrimaryKey val query: String,
    val searchedAtMs: Long,
)

@Immutable
sealed interface GapState {
    val gap: FeedGapEntity

    data class Available(
        override val gap: FeedGapEntity,
    ) : GapState

    data class Loading(
        override val gap: FeedGapEntity,
    ) : GapState

    data class Failed(
        override val gap: FeedGapEntity,
    ) : GapState

    fun start(): Loading? = if (this is Loading) null else Loading(gap)

    fun finish(filled: Boolean): GapState? =
        when {
            this !is Loading -> this
            filled -> null
            else -> Failed(gap)
        }
}

interface HistoryDaos {
    fun browseHistory(): BrowseHistoryDao

    fun searchHistory(): SearchHistoryDao

    fun sentComments(): SentCommentDao
}

@Database(
    entities = [
        StatusEntity::class, FeedEntryEntity::class, FeedGapEntity::class, ReadAnchorEntity::class,
        EmojiEntity::class, MuteRuleEntity::class, DraftEntity::class, FeedPreferenceEntity::class,
        BrowseHistoryEntity::class, SearchHistoryEntity::class, SentCommentEntity::class,
        MessageCacheEntity::class,
    ],
    version = 7,
)
abstract class WeiboDatabase :
    RoomDatabase(),
    HistoryDaos {
    abstract fun feed(): FeedDao

    abstract fun timelineRows(): TimelineRowsDao

    abstract fun feedState(): FeedStateDao

    abstract fun muteRules(): MuteRuleDao

    abstract fun drafts(): DraftDao

    abstract fun messageCache(): MessageCacheDao

    suspend fun verifyFixtureReadback(
        posts: List<Status>,
        emojis: Collection<Emoji>,
    ): Boolean =
        withTransaction {
            val entries = posts.distinctBy(Status::id)
            val first = entries.firstOrNull() ?: return@withTransaction false
            val last = entries.last()
            val dao = feed()
            val statuses = entries.map(Status::toEntity)
            val anchor = ReadAnchorEntity(FIXTURE_FEED, first.id, 0)
            val gap = FeedGapEntity(FIXTURE_FEED, first.id, last.id)
            val emojiRows = emojis.map { EmojiEntity(it.shortcode, it.url) }
            dao.putStatuses(statuses)
            dao.putEntries(entries.map { FeedEntryEntity(FIXTURE_FEED, it.id, it.id.toLongOrNull() ?: 0) })
            dao.putAnchor(anchor)
            dao.putGap(gap)
            dao.putEmojis(emojiRows)
            dao.readFeed(FIXTURE_FEED).toSet() == statuses.toSet() &&
                dao.readAnchor(FIXTURE_FEED) == anchor &&
                gap in dao.readGaps(FIXTURE_FEED) &&
                dao.readEmojis().containsAll(emojiRows)
        }

    suspend fun clearFeedCache() {
        clearCachedContent(includeAccountData = false)
        runCatching { openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").close() }
    }

    suspend fun clearAccountCache() = clearCachedContent(includeAccountData = true)

    private suspend fun clearCachedContent(includeAccountData: Boolean) =
        withTransaction { openHelper.writableDatabase.clearCachedRows(includeAccountData) }

    suspend fun mergeEmojis(emojis: Collection<Emoji>): Map<String, Emoji> =
        withTransaction {
            val dao = feed()
            if (emojis.isNotEmpty()) dao.putEmojis(emojis.map { EmojiEntity(it.shortcode, it.url) })
            dao.readEmojis().associate { it.shortcode to Emoji(it.shortcode, it.url) }
        }

    companion object {
        private const val FIXTURE_FEED = "loopback-m0"

        fun open(
            context: Context,
            name: String = "weibo.db",
        ): WeiboDatabase =
            Room
                .databaseBuilder(
                    context,
                    WeiboDatabase::class.java,
                    name,
                ).addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                ).build()
    }
}
