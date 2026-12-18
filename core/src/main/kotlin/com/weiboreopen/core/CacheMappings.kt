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

internal fun Status.withPreviousArticle(previous: Status?): Status {
    val priorRevision = previous?.takeIf { !it.isDeleted && samePost(it) && editCount == it.editCount }
    if (priorRevision == null || isDeleted) return this
    val original = repost?.withPreviousArticle(priorRevision.repost)
    val sameRepost = priorRevision.repost?.id == original?.id
    val priorArticle = priorRevision.article.takeIf { sameRepost }
    val mergedArticle = article.mergeArticle(priorArticle)
    val priorPreview = priorRevision.linkPreview.takeIf { sameRepost }
    val mergedPreview = if (mergedArticle == null) linkPreview.mergeLinkPreview(priorPreview) else null
    val merged = copy(article = mergedArticle, linkPreview = mergedPreview, repost = original)
    return merged.withLinkedPictures(priorRevision).withOwnedMedia()
}

internal fun Status.withCachedLongText(cached: Status?): Status {
    if (cached == null || !details.isLongText || hasFullText) return withPreviousArticle(cached)
    val sameRevision = !isDeleted && cached.hasFullText && samePost(cached) && editCount == cached.editCount
    val useCachedMedia = media.size < cached.media.size
    val mergedMedia = if (useCachedMedia) cached.media.map { it.preferringFreshLivePhoto(media) } else media
    return if (sameRevision) {
        val sameRepost = cached.repost?.id == repost?.id
        val mergedArticle = article.mergeArticle(cached.article.takeIf { sameRepost })
        val mergedPreview =
            if (mergedArticle == null) {
                linkPreview.mergeLinkPreview(cached.linkPreview.takeIf { sameRepost })
            } else {
                null
            }
        copy(
            article = mergedArticle,
            linkPreview = mergedPreview,
            repost = cached.repost?.takeIf { it.isDeleted } ?: repost?.withPreviousArticle(cached.repost),
            text = cached.text,
            textIsRaw = cached.textIsRaw,
            details = details.copy(isLongTextExpanded = true),
            media = mergedMedia,
            mediaMeta = if (useCachedMedia) cached.mediaMeta else mediaMeta,
            urlCards = (urlCards + cached.urlCards).distinctBy(UrlCard::url),
            pictureLinks = if (useCachedMedia) cached.pictureLinks else pictureLinks,
        ).withLinkedPictures(if (useCachedMedia) this else cached).withOwnedMedia()
    } else {
        withPreviousArticle(cached)
    }
}

private fun PostMedia.preferringFreshLivePhoto(freshMedia: List<PostMedia>): PostMedia {
    val cachedPicture = this as? PostMedia.Picture ?: return this
    val freshLive =
        freshMedia
            .filterIsInstance<PostMedia.Picture>()
            .firstOrNull { it.sameMedium(cachedPicture) }
            ?.livePhoto
    val upgradeable = parseLivePhotoWrapper(freshLive) != null && parseLivePhotoWrapper(cachedPicture.livePhoto) == null
    return if (upgradeable) cachedPicture.copy(livePhoto = freshLive) else this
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
