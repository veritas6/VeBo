package com.weiboreopen.core

/** The outer repost may repeat the original's media. Keep the original's ownership and indices. */
internal fun Status.withOwnedMedia(): Status {
    val status = copy(repost = healRepost()).clearDuplicatePreviews().withCardPictures()
    val original = status.repost?.takeUnless { it.isDeleted } ?: return status
    val owned = status.media.indices.filter { index -> original.media.none { status.media[index].sameMedium(it) } }
    return if (owned.size == status.media.size) {
        status
    } else {
        status.copy(
            media = owned.map(status.media::get),
            mediaMeta = owned.map { status.mediaMeta.getOrNull(it) ?: MediaMeta() },
        )
    }
}

internal fun extractShortUrls(
    primaryText: String,
    htmlText: String?,
    anchors: List<ParsedHtmlAnchor>?,
): Set<String> =
    buildSet {
        RichText.linksIn(primaryText).mapNotNullTo(this) { it.second.mediaShortUrl() }
        if (htmlText != null && htmlText != primaryText) {
            RichText.linksIn(htmlText).mapNotNullTo(this) { it.second.mediaShortUrl() }
        }
        val parsedAnchors = anchors ?: htmlText?.let(::parseHtmlAnchors) ?: parseHtmlAnchors(primaryText)
        for (anchor in parsedAnchors) {
            if (!anchor.hasHref) continue
            anchor.href.mediaShortUrl()?.let(::add)
        }
    }

private fun Status.healRepost(): Status? {
    val quoted = repost?.takeUnless { it.isDeleted } ?: return repost
    val inheritedCards =
        if (urlCards.isEmpty()) {
            emptyList()
        } else {
            val quotedShorts = extractShortUrls(quoted.text, null, null)
            urlCards.filter { card ->
                val short = card.shortUrl?.mediaShortUrl()
                short != null &&
                    short in quotedShorts &&
                    quoted.urlCards.none { it.shortUrl?.mediaShortUrl() == short }
            }
        }
    val merged = if (inheritedCards.isEmpty()) quoted else quoted.copy(urlCards = quoted.urlCards + inheritedCards)
    return merged.withCardPictures()
}

private fun Status.clearDuplicatePreviews(): Status {
    val dropArticle =
        isDeleted ||
            repost?.isDeleted == true ||
            article?.sameArticle(repost?.article) == true
    val effectiveArticle = if (dropArticle) null else article
    val dropLinkPreview =
        isDeleted ||
            repost?.isDeleted == true ||
            effectiveArticle != null ||
            linkPreview?.samePreview(repost?.linkPreview) == true ||
            (linkPreview != null && repost?.article?.url == linkPreview.url)
    return if (dropArticle || dropLinkPreview) {
        copy(
            article = effectiveArticle,
            linkPreview = if (dropLinkPreview) null else linkPreview,
        )
    } else {
        this
    }
}

/** Backfill picture links from cached urlCards when an older cache entry predates link picture parsing. */
private fun Status.withCardPictures(): Status {
    val candidates =
        if (urlCards.isEmpty()) {
            emptyList()
        } else {
            val textShorts = extractShortUrls(text, null, null)
            urlCards.mapNotNull { card ->
                val shortKey = card.shortUrl?.mediaShortUrl()
                val imageUrl =
                    if (shortKey != null && shortKey !in pictureLinks && shortKey in textShorts) {
                        pictureUrlFromLink(card.url)
                    } else {
                        null
                    }
                if (shortKey != null && imageUrl != null) shortKey to imageUrl else null
            }
        }
    if (candidates.isEmpty()) return this
    val extraMedia = mutableListOf<PostMedia>()
    val extraLinks = mutableMapOf<String, List<String>>()
    candidates.forEach { (shortKey, imageUrl) ->
        if (shortKey !in extraLinks) {
            val picture = PostMedia.Picture(imageUrl, null, null, null)
            val existing = (media + extraMedia).firstOrNull { it.sameMedium(picture) } as? PostMedia.Picture
            val resolved = existing?.url ?: imageUrl.also { extraMedia += picture }
            extraLinks[shortKey] = listOf(resolved)
        }
    }
    return copy(
        media = media + extraMedia,
        mediaMeta =
            media.indices.map { mediaMeta.getOrNull(it) ?: MediaMeta() } +
                List(extraMedia.size) { MediaMeta() },
        pictureLinks = pictureLinks + extraLinks,
    )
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
