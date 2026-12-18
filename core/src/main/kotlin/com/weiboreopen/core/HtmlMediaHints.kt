package com.weiboreopen.core

import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

internal data class HtmlMediaHints(
    val pictureLinks: List<Pair<String, String>>,
    val videoCards: List<UrlCard>,
) {
    companion object {
        val EMPTY = HtmlMediaHints(emptyList(), emptyList())
    }
}

private const val COMPIC_PATH_PREFIX = "/h5/comment/compic_id/"
private val sinaPhotoPathPrefixes =
    setOf("large", "mw2000", "original", "bmiddle", "orj960", "orj360", "thumbnail", "mw690", "mw1024", "wap720")
private val upgradableSinaSizes = setOf("bmiddle", "thumbnail", "orj360", "mw690")

internal fun HttpUrl.isCommentPicturePage(loopbackOrigin: HttpUrl?): Boolean {
    val allowedHost =
        host == "photo.weibo.com" ||
            (
                loopbackOrigin != null &&
                    host == loopbackOrigin.host &&
                    scheme == loopbackOrigin.scheme &&
                    port == loopbackOrigin.port
            )
    return allowedHost && encodedPath.startsWith(COMPIC_PATH_PREFIX) && encodedPath.length > COMPIC_PATH_PREFIX.length
}

internal fun HttpUrl.isDirectWeiboPhoto(): Boolean {
    val validHost = host.endsWith(".sinaimg.cn") && host != "h5.sinaimg.cn" && !encodedPath.startsWith("/upload/")
    val segments = pathSegments
    val last = segments.lastOrNull()?.substringBeforeLast('.').orEmpty()
    return validHost && (picturePid.matches(last) || segments.firstOrNull() in sinaPhotoPathPrefixes)
}

internal fun upgradeSinaImageToLarge(url: String): String {
    val parsed = url.toHttpUrlOrNull()
    val size = parsed?.pathSegments?.firstOrNull()
    return if (parsed != null && parsed.host.endsWith(".sinaimg.cn") && size in upgradableSinaSizes) {
        parsed
            .newBuilder()
            .setPathSegment(0, "large")
            .build()
            .toString()
    } else {
        url
    }
}

internal fun pictureUrlFromLink(
    raw: String?,
    loopbackOrigin: String? = null,
): String? {
    val normalized = mediaUrl(raw, loopbackOrigin)
    val parsed = normalized?.toHttpUrlOrNull()
    val origin = loopbackOrigin?.toHttpUrlOrNull()
    return when {
        normalized == null || parsed == null -> null
        parsed.isCommentPicturePage(origin) -> normalized
        parsed.host == "photo.weibo.com" -> parsed.photoPagePid()?.let(::pictureCdnUrl)
        parsed.isDirectWeiboPhoto() -> normalized
        else -> null
    }
}

private fun HttpUrl.photoPagePid(): String? {
    val fromQuery = queryParameter("pid")?.takeIf(picturePid::matches)
    val segments = pathSegments
    val pidIndex = segments.indexOf("pid")
    val fromPath = if (pidIndex >= 0) segments.getOrNull(pidIndex + 1)?.takeIf(picturePid::matches) else null
    return fromQuery ?: fromPath
}

internal fun htmlMediaHints(
    fields: Map<String, JsonElement>,
    loopbackOrigin: String?,
): HtmlMediaHints {
    val html = fields.text("text")?.takeIf { "<a" in it || "<A" in it }
    val anchors =
        html
            ?.let {
                Jsoup
                    .parseBodyFragment(it)
                    .select("a")
                    .filterNot(::isMentionOrTopicAnchor)
            }.orEmpty()
    val rawText = fields.text("text_raw")
    return when {
        anchors.isEmpty() -> HtmlMediaHints.EMPTY
        rawText != null -> pairedHtmlHints(rawText, anchors, loopbackOrigin)
        else -> htmlOnlyHints(anchors, loopbackOrigin)
    }
}

private fun pairedHtmlHints(
    rawText: String,
    anchors: List<Element>,
    loopbackOrigin: String?,
): HtmlMediaHints {
    val rawUrls = RichText.linksIn(rawText).map { it.second }
    val pictures = mutableListOf<Pair<String, String>>()
    val videos = mutableListOf<UrlCard>()
    val positional = anchors.size == rawUrls.size
    anchors.forEachIndexed { index, anchor ->
        val href = anchor.attr("href").trim()
        val shortKey =
            href.mediaShortUrl()
                ?: if (positional) rawUrls[index].mediaShortUrl() else null
        if (shortKey != null) {
            val image = anchorPictureUrl(anchor, loopbackOrigin)
            if (image != null) {
                pictures += shortKey to image
            } else {
                videoCardFromAnchor(anchor, href, shortKey)?.let(videos::add)
            }
        }
    }
    return HtmlMediaHints(pictures, videos)
}

private fun videoCardFromAnchor(
    anchor: Element,
    href: String,
    shortKey: String,
): UrlCard? {
    val normalizedHref = normalizedLink(href)
    val targetId = normalizedHref?.videoTargetId()
    return if (normalizedHref != null && targetId != null) {
        UrlCard(
            title = anchor.text().trim().ifBlank { normalizedHref },
            url = normalizedHref,
            shortUrl = "https://$shortKey",
            objectId = targetId,
        )
    } else {
        null
    }
}

private fun htmlOnlyHints(
    anchors: List<Element>,
    loopbackOrigin: String?,
): HtmlMediaHints {
    val pictures =
        anchors.mapNotNull { anchor ->
            val image = anchorPictureUrl(anchor, loopbackOrigin)
            val href = anchor.attr("href").trim()
            val key = href.mediaShortUrl() ?: href.substringAfter("//", "").takeIf(String::isNotBlank)
            if (image != null && key != null) key to image else null
        }
    return HtmlMediaHints(pictures, emptyList())
}

private fun anchorPictureUrl(
    anchor: Element,
    loopbackOrigin: String?,
): String? {
    val href = anchor.attr("href").trim()
    val pid = anchor.attr("data-pid").trim().takeIf(String::isNotEmpty)
    return pictureUrlFromLink(href, loopbackOrigin) ?: pid?.let(::pictureCdnUrl)
}

private fun isMentionOrTopicAnchor(anchor: Element): Boolean {
    val href = anchor.attr("href").trim()
    val label = anchor.text().trim()
    return anchor.hasAttr("usercard") ||
        href.startsWith("/n/") ||
        href.contains("://weibo.com/n/") ||
        href.contains("://m.weibo.cn/n/") ||
        href.contains("s.weibo.com/weibo") ||
        label.startsWith("@") ||
        (label.startsWith("#") && label.endsWith("#") && label.length > 2)
}

private fun normalizedLink(raw: String): String? =
    raw
        .let { if (it.startsWith("//")) "https:$it" else it }
        .toHttpUrlOrNull()
        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
        ?.newBuilder()
        ?.scheme("https")
        ?.build()
        ?.toString()
