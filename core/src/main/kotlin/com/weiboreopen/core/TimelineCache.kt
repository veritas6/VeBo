package com.weiboreopen.core

import androidx.room.withTransaction
import com.weiboreopen.core.engine.FeedReadAnchor
import com.weiboreopen.core.engine.ReverseTimelineState
import com.weiboreopen.core.engine.canonicalStatusId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal data class FeedSnapshot(
    val timeline: ReverseTimelineState = ReverseTimelineState(),
    val preferences: FeedPreferences = FeedPreferences(),
    val anchor: FeedReadAnchor? = null,
    val paginationInitialized: Boolean = false,
)

internal interface TimelineCache {
    fun observe(feedKey: String): Flow<FeedSnapshot>

    suspend fun read(feedKey: String): FeedSnapshot

    suspend fun saveAnchor(anchor: FeedReadAnchor) = update(anchor.feedKey) { it.copy(anchor = anchor) }

    suspend fun update(
        feedKey: String,
        transform: (FeedSnapshot) -> FeedSnapshot,
    )
}

internal class RoomTimelineCache(
    private val database: WeiboDatabase,
) : TimelineCache {
    private val dao get() = database.feed()
    private val state get() = database.feedState()

    override fun observe(feedKey: String): Flow<FeedSnapshot> =
        database.invalidationTracker
            .createFlow("StatusEntity", "FeedEntryEntity", "FeedGapEntity", "FeedPreferenceEntity")
            .map { read(feedKey) }
            .combine(state.observeAnchor(feedKey).distinctUntilChanged()) { feed, anchor ->
                feed.copy(anchor = anchor?.toAnchor())
            }

    override suspend fun saveAnchor(anchor: FeedReadAnchor) = dao.putAnchor(anchor.toEntity())

    override suspend fun read(feedKey: String): FeedSnapshot = database.withTransaction { readSnapshot(feedKey) }

    private suspend fun readSnapshot(feedKey: String): FeedSnapshot {
        val preference = state.readPreference(feedKey)
        val posts =
            dao
                .readFeed(feedKey)
                .map { database.feedProjection(it.toStatus()) }
                .distinctBy { canonicalStatusId(it.id) }
        return FeedSnapshot(
            ReverseTimelineState(
                posts,
                dao.readGaps(feedKey).map(FeedGapEntity::toGap),
                preference?.nextCursor,
            ),
            (preference ?: state.readPreference("home").takeIf { feedKey.startsWith("group:") }).toPreferences(),
            dao.readAnchor(feedKey)?.toAnchor(),
            preference?.paginationInitialized ?: false,
        )
    }

    override suspend fun update(
        feedKey: String,
        transform: (FeedSnapshot) -> FeedSnapshot,
    ): Unit =
        database.withTransaction {
            val before = readSnapshot(feedKey)
            val after = transform(before)
            val existing = before.timeline.posts.associateBy { canonicalStatusId(it.id) }
            val changes =
                after.timeline.posts
                    .map { post ->
                        val canonical = post.withCanonicalId()
                        val prior =
                            existing[canonical.id]
                                ?: database.timelineRows().readStatus(canonical.id)?.toStatus()
                        canonical.withCachedLongText(prior)
                    }.filter { existing[it.id] != it }
            if (changes.isNotEmpty()) {
                val rows =
                    changes.flatMap { post ->
                        if (post.details.isLongText && !post.details.isLongTextExpanded) {
                            val cached = database.timelineRows().readStatus(post.id)?.toStatus()
                            post.withCachedLongText(cached).rowsWithExcerpt(post)
                        } else {
                            listOf(post.toEntity())
                        }
                    }
                dao.putStatuses(rows)
                dao.putEntries(
                    changes.filterNot { it.id in existing }.map {
                        FeedEntryEntity(
                            feedKey,
                            it.id,
                            it.id.toLongOrNull() ?: 0,
                        )
                    },
                )
            }
            if (after.timeline.gaps != before.timeline.gaps) {
                state.clearGaps(feedKey)
                state.putGaps(after.timeline.gaps.map { it.toEntity() })
            }
            if (after.anchor != before.anchor) {
                val anchor = after.anchor
                if (anchor == null) state.deleteAnchor(feedKey) else dao.putAnchor(anchor.toEntity())
            }
            if (after.preferences != before.preferences ||
                after.timeline.nextCursor != before.timeline.nextCursor ||
                after.paginationInitialized != before.paginationInitialized
            ) {
                val preferences = after.preferences
                state.putPreference(
                    FeedPreferenceEntity(
                        feedKey,
                        preferences.sortOrder.name,
                        preferences.filterAds,
                        after.timeline.nextCursor,
                        after.paginationInitialized,
                    ),
                )
            }
        }
}

// Only expanded posts need a second projection. Remote numeric IDs cannot collide with these keys.
private fun excerptKey(id: String): String = "excerpt:$id"

internal fun Status.withCanonicalId(): Status {
    val canonical = canonicalStatusId(id)
    val canonicalRepost = repost?.withCanonicalId()
    return if (canonical == id && canonicalRepost === repost) {
        this
    } else {
        copy(id = canonical, repost = canonicalRepost)
    }
}

internal fun Status.rowsWithExcerpt(excerpt: Status): List<StatusEntity> {
    val rows = mutableListOf(toEntity())
    if (details.isLongTextExpanded && !excerpt.details.isLongTextExpanded) {
        rows += excerpt.toEntity().copy(id = excerptKey(id))
    }
    return rows
}

private suspend fun WeiboDatabase.feedProjection(full: Status): Status {
    if (!full.details.isLongTextExpanded) return full
    val excerpt = timelineRows().readStatus(excerptKey(full.id))?.toStatus()
    return if (excerpt == null || !excerpt.samePost(full) || excerpt.editCount != full.editCount) {
        full
    } else {
        val mergedArticle = full.article.mergeArticle(excerpt.article)
        val mergedPreview =
            if (mergedArticle == null) full.linkPreview.mergeLinkPreview(excerpt.linkPreview) else null
        full
            .copy(
                article = mergedArticle,
                linkPreview = mergedPreview,
                text = excerpt.text,
                textIsRaw = excerpt.textIsRaw,
                media = excerpt.media,
                mediaMeta = excerpt.mediaMeta,
                pictureLinks = excerpt.pictureLinks,
                urlCards = excerpt.urlCards,
                details = full.details.copy(isLongTextExpanded = false),
            ).withLinkedPictures(full)
            .withOwnedMedia()
    }
}
