package com.weiboreopen.core

import com.weiboreopen.core.engine.FeedReadAnchor
import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.TimelineGap
import com.weiboreopen.core.engine.canonicalStatusId
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

private const val MAX_DECODED_STATUS_CACHE = 2048
private val decodedStatusCache = ConcurrentHashMap<String, Pair<String, Status>>()

internal fun Status.toEntity(): StatusEntity {
    val canonical = withCanonicalId()
    return StatusEntity(
        canonical.id,
        canonical.text,
        canonical.createdAt?.toEpochMilli(),
        WeiboJson.encodeToString(canonical),
    )
}

internal fun StatusEntity.toStatus(): Status =
    statusJson?.let { decodeCachedStatus(id, it) }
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

private fun decodeCachedStatus(
    id: String,
    json: String,
): Status? {
    val hit = decodedStatusCache[id]
    return if (hit != null && hit.first == json) {
        hit.second
    } else {
        runCatching { WeiboJson.decodeFromString<Status>(json).withOwnedMedia() }
            .getOrNull()
            ?.also { decoded ->
                if (decodedStatusCache.size >= MAX_DECODED_STATUS_CACHE) decodedStatusCache.clear()
                decodedStatusCache[id] = json to decoded
            }
    }
}

internal fun Status.samePost(other: Status): Boolean =
    id.isNotBlank() &&
        canonicalStatusId(id) == canonicalStatusId(other.id) &&
        mblogId.isNotBlank() &&
        mblogId == other.mblogId &&
        (author.id.isBlank() || other.author.id.isBlank() || author.id == other.author.id)

internal val Status.hasFullText: Boolean
    get() = details.isLongText && details.isLongTextExpanded && text.isNotBlank() && !isDeleted

private fun Status.isOlderThan(other: Status?): Boolean =
    other != null && !isDeleted && !other.isDeleted && sameNewerRevision(other)

private fun Status.sameNewerRevision(other: Status): Boolean = samePost(other) && other.editCount > editCount

internal fun Status.withPreviousArticle(previous: Status?): Status {
    val priorRevision = previous?.takeIf { !it.isDeleted && samePost(it) && editCount == it.editCount }
    return when {
        isOlderThan(previous) -> requireNotNull(previous)
        priorRevision == null || isDeleted -> this
        else -> {
            val original = repost?.withPreviousArticle(priorRevision.repost)
            val sameRepost = priorRevision.repost?.id == original?.id
            val mergedArticle = article.mergeArticle(priorRevision.article.takeIf { sameRepost })
            val mergedPreview =
                if (mergedArticle == null) {
                    linkPreview.mergeLinkPreview(priorRevision.linkPreview.takeIf { sameRepost })
                } else {
                    null
                }
            copy(article = mergedArticle, linkPreview = mergedPreview, repost = original)
                .withLinkedPictures(priorRevision)
                .withOwnedMedia()
        }
    }
}

internal fun Status.withCachedLongText(cached: Status?): Status {
    val sameExpanded =
        cached != null && !isDeleted && cached.hasFullText && samePost(cached) && editCount == cached.editCount
    return when {
        isOlderThan(cached) -> requireNotNull(cached)
        cached == null || !details.isLongText || hasFullText -> withPreviousArticle(cached)
        sameExpanded -> mergeExpandedFromCache(cached)
        else -> withPreviousArticle(cached)
    }
}

private fun Status.mergeExpandedFromCache(cached: Status): Status {
    val useCachedMedia = media.size < cached.media.size
    val mergedMedia = if (useCachedMedia) cached.media.map { it.preferringFreshLivePhoto(media) } else media
    val sameRepost = cached.repost?.id == repost?.id
    val mergedArticle = article.mergeArticle(cached.article.takeIf { sameRepost })
    val mergedPreview =
        if (mergedArticle == null) linkPreview.mergeLinkPreview(cached.linkPreview.takeIf { sameRepost }) else null
    return copy(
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
