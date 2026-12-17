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

/** A partial response (especially long text) can omit pictures carried by short links. */
internal fun Status.withLinkedPictures(previous: Status): Status {
    val missing = previous.pictureLinks - pictureLinks.keys
    if (missing.isEmpty() || repost?.id != previous.repost?.id) return this
    val urls = missing.values.flatten().toSet()
    val indices =
        previous.media.indices.filter { index ->
            val picture = previous.media[index] as? PostMedia.Picture
            picture != null && picture.url in urls && media.none { it.sameMedium(picture) }
        }
    return copy(
        pictureLinks = missing + pictureLinks,
        media = media + indices.map(previous.media::get),
        mediaMeta =
            media.indices.map { mediaMeta.getOrNull(it) ?: MediaMeta() } +
                indices.map { previous.mediaMeta.getOrNull(it) ?: MediaMeta() },
    )
}

internal fun PostMedia.sameMedium(other: PostMedia): Boolean =
    when {
        this is PostMedia.Video && other is PostMedia.Video ->
            (objectId != null && objectId == other.objectId) ||
                variants.any { a -> other.variants.any { b -> a.url == b.url } }
        this is PostMedia.Picture && other is PostMedia.Picture ->
            url == other.url ||
                (url.pictureId() != null && url.pictureId() == other.url.pictureId()) ||
                (thumbnailUrl != null && thumbnailUrl == other.thumbnailUrl) ||
                url == other.thumbnailUrl ||
                thumbnailUrl == other.url
        else -> false
    }

private fun String.pictureId(): String? =
    substringBefore('?').substringAfterLast('/').substringBeforeLast('.').takeIf { picturePid.matches(it) }
