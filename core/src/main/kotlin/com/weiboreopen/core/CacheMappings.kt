package com.weiboreopen.core

import com.weiboreopen.core.engine.FeedReadAnchor
import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.TimelineGap
import java.time.Instant

internal fun Status.toEntity(): StatusEntity =
    StatusEntity(id, text, createdAt?.toEpochMilli(), WeiboJson.encodeToString(this))

internal fun StatusEntity.toStatus(): Status =
    statusJson?.let { cached ->
        runCatching { WeiboJson.decodeFromString<Status>(cached).withOwnedMedia() }.getOrNull()
    }
        ?: Status(
            id,
            id,
            Author("", "微博用户", null),
            text,
            createdAtMs?.let(Instant::ofEpochMilli),
            PostDetails(false, AdSignals(false, null, null, null, false, false), null, null),
            emptyList(),
            null,
        )

internal fun Status.samePost(other: Status): Boolean =
    id.isNotBlank() &&
        id == other.id &&
        mblogId.isNotBlank() &&
        mblogId == other.mblogId &&
        (author.id.isBlank() || other.author.id.isBlank() || author.id == other.author.id)

internal val Status.hasFullText: Boolean
    get() = details.isLongText && details.isLongTextExpanded && text.isNotBlank() && !isDeleted

internal fun Status.withCachedLongText(cached: Status?): Status {
    if (cached == null || !details.isLongText || hasFullText) return this
    val sameRevision = !isDeleted && cached.hasFullText && samePost(cached) && editCount == cached.editCount
    val useCachedMedia = media.size < cached.media.size
    return if (sameRevision) {
        copy(
            text = cached.text,
            textIsRaw = cached.textIsRaw,
            details = details.copy(isLongTextExpanded = true),
            media = if (useCachedMedia) cached.media else media,
            mediaMeta = if (useCachedMedia) cached.mediaMeta else mediaMeta,
            urlCards = (urlCards + cached.urlCards).distinctBy(UrlCard::url),
        ).withOwnedMedia()
    } else {
        this
    }
}

internal fun FeedPreferenceEntity?.toPreferences(): FeedPreferences =
    FeedPreferences(
        FeedSortOrder.entries.firstOrNull { it.name == this?.sortOrder } ?: FeedSortOrder.NewestFirst,
        this?.filterAds ?: true,
    )

internal fun FeedGapEntity.toGap(): TimelineGap =
    TimelineGap(gapId ?: "$feedKey:$upperId:$lowerId", feedKey, upperId, lowerId, nextCursor = nextCursor ?: upperId)

internal fun TimelineGap.toEntity(): FeedGapEntity =
    FeedGapEntity(feedKey, upperStatusId, lowerStatusId, nextCursor, gapId)

internal fun ReadAnchorEntity.toAnchor(): FeedReadAnchor =
    FeedReadAnchor(feedKey, anchorStatusId, anchorOffsetPx, updatedAtMs)

internal fun FeedReadAnchor.toEntity(): ReadAnchorEntity =
    ReadAnchorEntity(feedKey, anchorStatusId, anchorOffsetPx, updatedAtMs)
