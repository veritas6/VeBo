package com.weiboreopen.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val mediaShortLink = Regex("""(?:https?:)?//(t\.cn/\w+)""")

internal fun String.mediaShortUrl(): String? = mediaShortLink.matchEntire(this)?.groupValues?.get(1)

internal fun String.normalizedVideoId(): String = removePrefix("1034:").removePrefix("230444")

internal fun Status.resolvedMediaLinks(): Set<String> {
    val playable = videos.filter { it.preferredUrl != null }
    if (playable.isEmpty()) return pictureLinks.keys
    val links = pictureLinks.keys.toMutableSet()
    playable.mapNotNullTo(links) { it.shortUrl }
    val ids = playable.mapNotNull { it.objectId }.toSet()
    for (card in urlCards) {
        val short = card.shortUrl?.mediaShortUrl() ?: continue
        val target = card.objectId?.normalizedVideoId() ?: card.url.videoTargetId()
        if (target in ids) links.add(short)
    }
    return links
}

internal fun String.videoTargetId(): String? {
    val url = toHttpUrlOrNull() ?: return null
    val path = url.encodedPath
    return when {
        url.host != "weibo.com" && !url.host.endsWith(".weibo.com") -> null
        path.startsWith("/tv/show/") ->
            url.pathSegments.getOrNull(2)?.takeIf(String::isNotBlank)
                ?: url.queryParameter("fid")
                ?: url.queryParameter("object_id")
        path == "/show" || path.startsWith("/show/") ->
            url.queryParameter("fid")
                ?: url.queryParameter("object_id")
                ?: url.pathSegments.getOrNull(1)?.takeIf(String::isNotBlank)
        path == "/media/play" -> url.queryParameter("fid") ?: url.queryParameter("object_id")
        else -> null
    }?.normalizedVideoId()
}
