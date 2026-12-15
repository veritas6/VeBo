package com.weiboreopen.core

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Successful outgoing comments observed by this account, not a server history mirror. */
@Entity
data class SentCommentEntity(
    @PrimaryKey val id: String,
    val statusId: String,
    val text: String,
    val sentAtMs: Long,
)

@Dao
interface SentCommentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(comment: SentCommentEntity)

    @Query(
        "SELECT * FROM SentCommentEntity WHERE instr(lower(text), lower(:query)) > 0 OR :query = '' " +
            "ORDER BY sentAtMs DESC, id DESC LIMIT :limit OFFSET :offset",
    )
    suspend fun search(
        query: String,
        limit: Int,
        offset: Int,
    ): List<SentCommentEntity>

    @Query(
        "SELECT * FROM SentCommentEntity WHERE instr(lower(text), lower(:query)) > 0 OR :query = '' " +
            "ORDER BY sentAtMs DESC, id DESC LIMIT :limit",
    )
    fun observeSearch(
        query: String,
        limit: Int,
    ): Flow<List<SentCommentEntity>>
}
