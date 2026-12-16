package com.weiboreopen.core

/** The outer repost may repeat the original's media. Keep the original's ownership and indices. */
internal fun Status.withOwnedMedia(): Status {
    val status =
        if (isDeleted || repost?.isDeleted == true || article?.sameArticle(repost?.article) == true) {
            copy(article = null)
        } else {
            this
        }
    val original = repost?.takeUnless { it.isDeleted } ?: return status
    val owned = media.indices.filter { index -> original.media.none { media[index].sameMedium(it) } }
    return if (owned.size == media.size) {
        status
    } else {
        status.copy(media = owned.map(media::get), mediaMeta = owned.map { mediaMeta.getOrNull(it) ?: MediaMeta() })
    }
}

private fun PostMedia.sameMedium(other: PostMedia): Boolean =
    when {
        this is PostMedia.Video && other is PostMedia.Video ->
            (objectId != null && objectId == other.objectId) ||
                variants.any { a -> other.variants.any { b -> a.url == b.url } }
        this is PostMedia.Picture && other is PostMedia.Picture ->
            url == other.url ||
                (thumbnailUrl != null && thumbnailUrl == other.thumbnailUrl) ||
                url == other.thumbnailUrl ||
                thumbnailUrl == other.url
        else -> false
    }
