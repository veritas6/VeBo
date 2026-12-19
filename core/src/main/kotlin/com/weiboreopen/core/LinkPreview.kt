package com.weiboreopen.core

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Immutable
@Serializable
enum class LinkPreviewKind {
    ExternalArticle,
    Webpage,
}

@Immutable
@Serializable
data class LinkPreview(
    val kind: LinkPreviewKind,
    val title: String,
    val url: String,
    val sourceHost: String,
    val id: String? = null,
    val subtitle: String? = null,
    val cover: String? = null,
    val thumbnail: String? = null,
    val shortUrl: String? = null,
) {
    val displayHost: String?
        get() = sourceHost.lowercase().removePrefix("www.").takeIf { it.isNotBlank() && it != "t.cn" }

    fun samePreview(other: LinkPreview?): Boolean =
        other != null &&
            kind == other.kind &&
            ((!id.isNullOrBlank() && id == other.id) || url == other.url)
}

internal fun LinkPreview?.mergeLinkPreview(previous: LinkPreview?): LinkPreview? =
    when {
        this == null -> previous
        previous == null || !samePreview(previous) -> this
        else ->
            copy(
                id = id ?: previous.id,
                subtitle = subtitle ?: previous.subtitle,
                cover = cover ?: previous.cover,
                thumbnail = thumbnail ?: previous.thumbnail,
                shortUrl = shortUrl ?: previous.shortUrl,
            )
    }

private const val MAX_INLINE_LABEL_CHARS = 18
private const val WEIBO_ARTICLE_CARD_CODE = "11"
private const val WEIBO_LINK_URL_TYPE = "39"

private val shortCodePattern = Regex("""^https?://t\.cn/([A-Za-z0-9_-]+)$""", RegexOption.IGNORE_CASE)
private val externalArticleTypes = setOf("article", "ttarticle", "fangle", "wb_collection", "wenda")
private val webpageTypes = setOf("webpage", "link", "web", "page", "url", WEIBO_LINK_URL_TYPE)
private val excludedCardTypes =
    setOf(
        "video",
        "live",
        "story",
        "podcast_audio",
        "audio",
        "adfeedvideo",
        "adfeedevent",
        "adfeedcollection",
        "hudongvote",
        "vote",
        "place",
        "location",
        "topic",
        "super_topic",
        "supertopic",
        "chaohua",
        "cardlist",
        "user",
        "music",
        "movie",
        "book",
        "product",
        "goods",
        "shop",
        "hongbao",
        "redpacket",
        "pic",
        "image",
        "livephoto",
        "live_photo",
        "dynamic",
        "gif",
    )
private val excludedPageIdPrefixes =
    listOf("230444", "231601", "232861", "232912", "232911", "230632", "232510", "231121", "100808", "230677", "100101")
private val genericLinkTitles =
    setOf(
        "网页链接",
        "查看全文",
        "查看图片",
        "查看动图",
        "视频",
        "微博视频",
        "秒拍视频",
        "链接",
        "图片评论",
        "评论配图",
    )
private val videoMediaKeys =
    setOf("stream_url", "stream_url_hd", "playback_list", "mp4_hd_url", "mp4_sd_url", "hls_url")
private val ipv4Pattern = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")

internal fun String.tcnShortCode(): String? = shortCodePattern.matchEntire(trim())?.groupValues?.get(1)

internal fun String?.matchesShortUrl(candidate: String?): Boolean {
    if (this == null || candidate == null) return false
    val code = tcnShortCode()
    val otherCode = candidate.tcnShortCode()
    return if (code != null && otherCode != null) code == otherCode else this == candidate
}

internal fun Set<String>.shortCodes(): Set<String> =
    mapNotNullTo(mutableSetOf()) { raw ->
        raw.tcnShortCode() ?: raw.substringAfter("t.cn/", "").takeIf(String::isNotBlank)
    }

internal fun validWebUrl(
    raw: String?,
    loopbackOrigin: String? = null,
): HttpUrl? {
    val parsed = httpCandidate(raw)?.toHttpUrlOrNull() ?: return null
    val blocked = parsed.username.isNotEmpty() || parsed.password.isNotEmpty()
    return when {
        blocked -> null
        parsed.matchesLoopbackOrigin(loopbackOrigin) -> parsed
        parsed.port != HttpUrl.defaultPort(parsed.scheme) || parsed.host.isForbiddenExternalHost() -> null
        parsed.isHttps -> parsed
        else -> parsed.newBuilder().scheme("https").build()
    }
}

private fun HttpUrl.matchesLoopbackOrigin(loopbackOrigin: String?): Boolean {
    val loopback = parseLoopbackOrigin(loopbackOrigin) ?: return false
    return (host == "127.0.0.1" || host == "10.0.2.2") &&
        host == loopback.host &&
        scheme == loopback.scheme &&
        port == loopback.port
}

private fun String.isForbiddenExternalHost(): Boolean {
    val lower = lowercase()
    val local = lower == "localhost" || lower.endsWith(".localhost")
    val literal = ipv4Pattern.matches(lower) || ':' in lower
    return '.' !in lower || local || literal
}

internal fun normalizeWebUrlString(
    raw: String?,
    loopbackOrigin: String? = null,
): String? = validWebUrl(raw, loopbackOrigin)?.toString()

internal fun Map<String, JsonElement>.linkPreview(
    origin: String?,
    excludedShortCodes: Set<String> = emptySet(),
    hasVideo: Boolean = false,
    urlStructEntries: List<JsonElement>? = null,
): LinkPreview? {
    val page = this["page_info"].fields
    val links = (urlStructEntries ?: (this["url_struct"] ?: this["urlStruct"]).rows).map { it.fields }
    val fromPage = pageLinkPreview(page, links, origin)
    val fromLinks =
        if (fromPage?.kind == LinkPreviewKind.ExternalArticle) {
            null
        } else {
            urlStructLinkPreview(links, origin, excludedShortCodes, hasVideo || page.isExcludedCard())
        }
    return when {
        fromPage?.kind == LinkPreviewKind.ExternalArticle -> fromPage
        fromLinks?.kind == LinkPreviewKind.ExternalArticle -> fromLinks
        else -> fromPage ?: fromLinks
    }
}

private fun pageLinkPreview(
    page: Map<String, JsonElement>,
    links: List<Map<String, JsonElement>>,
    origin: String?,
): LinkPreview? {
    val kind = page.takeUnless { it.isEmpty() || it.isExcludedCard() }?.previewKind() ?: return null
    val matching = matchLinksForPage(page, links, origin)
    val title = page.meaningfulTitle() ?: matching.firstNotNullOfOrNull { it.meaningfulTitle() }
    val target = resolvePageTarget(page, matching, kind, origin)
    return if (title == null || target == null) {
        null
    } else {
        val (pageCover, pageThumb) = page.extractCover(origin)
        val linkCovers = matching.map { it.extractCover(origin) }
        LinkPreview(
            kind = kind,
            title = title,
            url = target.toString(),
            sourceHost = target.host.lowercase(),
            id = page.rawPageKey(),
            subtitle = page.previewSubtitle(),
            cover = pageCover ?: linkCovers.firstNotNullOfOrNull { it.first },
            thumbnail = pageThumb ?: linkCovers.firstNotNullOfOrNull { it.second },
            shortUrl = resolveSingleShortUrl(page, matching, links, target.toString(), origin),
        )
    }
}

private fun urlStructLinkPreview(
    links: List<Map<String, JsonElement>>,
    origin: String?,
    excludedShortCodes: Set<String>,
    suppressWebpage: Boolean,
): LinkPreview? {
    val candidates = links.mapNotNull { it.toUrlStructPreview(origin, excludedShortCodes, suppressWebpage) }
    val articles = candidates.filter { it.kind == LinkPreviewKind.ExternalArticle }.distinctBy { it.id ?: it.url }
    return when {
        articles.size == 1 -> articles.single()
        articles.size > 1 -> null
        else -> candidates.filter { it.kind == LinkPreviewKind.Webpage }.distinctBy { it.id ?: it.url }.singleOrNull()
    }
}

private fun Map<String, JsonElement>.toUrlStructPreview(
    origin: String?,
    excludedShortCodes: Set<String>,
    suppressWebpage: Boolean,
): LinkPreview? {
    val code = shortTarget()?.tcnShortCode()
    val blocked = (code != null && code in excludedShortCodes) || isExcludedCard() || hasPicturePayload()
    val kind = if (blocked) null else urlStructKind(suppressWebpage)
    val title = kind?.let { meaningfulTitle() }
    val target =
        kind
            ?.let {
                directNonShortTarget(origin)
                    ?: if (it == LinkPreviewKind.ExternalArticle) shortWebTarget(origin) else null
            }?.takeUnless(HttpUrl::isNonWebpageWeiboMedia)
    return if (kind == null || title == null || target == null) {
        null
    } else {
        val (cover, thumbnail) = extractCover(origin)
        LinkPreview(
            kind = kind,
            title = title,
            url = target.toString(),
            sourceHost = target.host.lowercase(),
            id = rawPageKey(),
            subtitle = previewSubtitle(),
            cover = cover,
            thumbnail = thumbnail,
            shortUrl = shortTarget(),
        )
    }
}

private fun Map<String, JsonElement>.isExcludedCard(): Boolean {
    val types = listOf("type", "object_type").mapNotNull { text(it)?.lowercase() }
    val pageId = rawPageKey()?.substringAfterLast(':')
    val excludedPrefix = pageId != null && excludedPageIdPrefixes.any { pageId.startsWith(it) }
    val hasMediaSignals =
        this["media_info"].fields.keys.any { it in videoMediaKeys } ||
            this["card_info"] != null ||
            this["slide_cover"] != null
    return types.any { it in excludedCardTypes } || excludedPrefix || hasMediaSignals
}

private fun Map<String, JsonElement>.hasPicturePayload(): Boolean =
    this["pic_infos"].fields.isNotEmpty() ||
        this["pic_ids"].rows.isNotEmpty() ||
        this["pics"].rows.isNotEmpty() ||
        text("pic_url") != null

private fun Map<String, JsonElement>.previewKind(): LinkPreviewKind? {
    val types = listOf("object_type", "type").mapNotNull { text(it)?.lowercase() }
    return when {
        types.any { it in externalArticleTypes } -> LinkPreviewKind.ExternalArticle
        types.any { it in webpageTypes || it == WEIBO_ARTICLE_CARD_CODE } -> LinkPreviewKind.Webpage
        else -> null
    }
}

private fun Map<String, JsonElement>.urlStructKind(suppressWebpage: Boolean): LinkPreviewKind? {
    val types = listOf("object_type", "type").mapNotNull { text(it)?.lowercase() }
    val urlType = text("url_type")?.lowercase()
    return when {
        types.any { it in externalArticleTypes } -> LinkPreviewKind.ExternalArticle
        suppressWebpage -> null
        types.any { it in webpageTypes } || urlType == WEIBO_LINK_URL_TYPE -> LinkPreviewKind.Webpage
        types.isEmpty() && urlType == null -> LinkPreviewKind.Webpage
        else -> null
    }
}

private fun Map<String, JsonElement>.rawPageKey(): String? =
    listOf("page_id", "object_id").firstNotNullOfOrNull { raw ->
        text(raw)?.trim()?.takeIf { it.isNotEmpty() }
    }

private fun Map<String, JsonElement>.meaningfulTitle(): String? =
    listOf("content1", "page_title", "title", "url_title").firstNotNullOfOrNull { key ->
        text(key)
            ?.let(RichText::plainText)
            ?.trim()
            ?.takeIf { candidate ->
                candidate.isNotEmpty() &&
                    candidate !in genericLinkTitles &&
                    validWebUrl(candidate) == null
            }
    }

private fun Map<String, JsonElement>.previewSubtitle(): String? =
    listOf("content2", "page_desc").firstNotNullOfOrNull { key ->
        text(key)?.let(RichText::plainText)?.trim()?.takeIf(String::isNotEmpty)
    }

private fun Map<String, JsonElement>.directNonShortTarget(origin: String?): HttpUrl? =
    listOf("page_url", "long_url", "ori_url", "h5_target_url", "url")
        .firstNotNullOfOrNull { key ->
            val candidate = validWebUrl(text(key), origin) ?: return@firstNotNullOfOrNull null
            candidate.takeUnless { it.host.equals("t.cn", ignoreCase = true) }
        }

private fun Map<String, JsonElement>.shortWebTarget(origin: String?): HttpUrl? =
    shortTarget()?.let { validWebUrl(it, origin) }

private fun matchLinksForPage(
    page: Map<String, JsonElement>,
    links: List<Map<String, JsonElement>>,
    origin: String?,
): List<Map<String, JsonElement>> {
    val pageId = page.rawPageKey()
    val pageShort = page.shortTarget()
    val pageUrl = page.directNonShortTarget(origin)?.toString()
    val byId =
        pageId
            ?.let { id ->
                links.filter { link ->
                    val linkId = link.rawPageKey()
                    linkId != null && (linkId == id || linkId.substringAfterLast(':') == id.substringAfterLast(':'))
                }
            }.orEmpty()
    val byShort = pageShort?.let { short -> links.filter { it.shortTarget().matchesShortUrl(short) } }.orEmpty()
    val byUrl = pageUrl?.let { url -> links.filter { it.directNonShortTarget(origin)?.toString() == url } }.orEmpty()
    return byId.ifEmpty { byShort.ifEmpty { byUrl } }
}

private fun resolvePageTarget(
    page: Map<String, JsonElement>,
    matching: List<Map<String, JsonElement>>,
    kind: LinkPreviewKind,
    origin: String?,
): HttpUrl? =
    page.directNonShortTarget(origin)
        ?: matching.firstNotNullOfOrNull { it.directNonShortTarget(origin) }
        ?: page.wendaFallbackUrl()
        ?: if (kind == LinkPreviewKind.ExternalArticle || kind == LinkPreviewKind.Webpage) {
            page.shortWebTarget(origin) ?: matching.firstNotNullOfOrNull { it.shortWebTarget(origin) }
        } else {
            null
        }

private fun Map<String, JsonElement>.wendaFallbackUrl(): HttpUrl? {
    val isWenda = listOf("object_type", "type").any { text(it)?.equals("wenda", ignoreCase = true) == true }
    val pageId = if (isWenda) rawPageKey()?.substringAfterLast(':').validCreatedId() else null
    val url =
        when {
            pageId == null -> null
            pageId.startsWith("231347") -> "https://weibo.com/p/$pageId/wenda_home"
            pageId.startsWith("231068") -> "https://weibo.com/ttwenda/p/show?id=$pageId"
            pageId.startsWith("231745") -> "https://weibo.com/p/$pageId"
            else -> null
        }
    return url?.toHttpUrlOrNull()
}

private fun resolveSingleShortUrl(
    page: Map<String, JsonElement>,
    matching: List<Map<String, JsonElement>>,
    allLinks: List<Map<String, JsonElement>>,
    targetUrl: String,
    origin: String?,
): String? {
    val candidates =
        (matching.mapNotNull { it.shortTarget() } + listOfNotNull(page.shortTarget()))
            .distinctBy { it.tcnShortCode() ?: it }
    val single = candidates.singleOrNull() ?: return null
    val sameShort = allLinks.filter { it.text("short_url").matchesShortUrl(single) }
    val conflict =
        sameShort.any { link ->
            val linkTarget = link.directNonShortTarget(origin)?.toString()
            linkTarget != null && linkTarget != targetUrl
        }
    return single.takeUnless { conflict }
}

private fun HttpUrl.isNonWebpageWeiboMedia(): Boolean {
    val host = host.lowercase()
    return when {
        host == "photo.weibo.com" && encodedPath.contains("/compic") -> true
        host == "video.weibo.com" -> true
        (host == "weibo.com" || host.endsWith(".weibo.com")) &&
            (encodedPath.startsWith("/tv/show/") || encodedPath.startsWith("/show/")) -> true
        else -> false
    }
}

internal fun List<TextSpan>.applyInlineLinkLabels(urlCards: List<UrlCard>): List<TextSpan> =
    if (urlCards.isEmpty()) {
        this
    } else {
        map { span -> span.toInlineLinkSpan(urlCards) }
    }

private fun TextSpan.toInlineLinkSpan(urlCards: List<UrlCard>): TextSpan {
    val accent = this as? TextSpan.Accent
    val rawLink =
        accent
            ?.takeIf { it.target == null && (it.text.startsWith("http://") || it.text.startsWith("https://")) }
            ?.text
    val matched = rawLink?.let(urlCards::matchingCard)
    return matched?.let { TextSpan.Accent(text = "${inlineLinkLabel(it.title)} ↗", target = it.url) } ?: this
}

private fun List<UrlCard>.matchingCard(rawLink: String): UrlCard? {
    val code = rawLink.tcnShortCode()
    val normalized = normalizeWebUrlString(rawLink)
    val matches =
        filter { card ->
            (code != null && card.shortUrl?.tcnShortCode() == code) ||
                (normalized != null && normalizeWebUrlString(card.url) == normalized)
        }
    return matches.distinctBy { it.url }.singleOrNull()
}

private fun inlineLinkLabel(rawTitle: String): String {
    val clean = RichText.plainText(rawTitle).trim()
    return when {
        clean.isEmpty() || validWebUrl(clean) != null -> "网页链接"
        clean in genericLinkTitles -> "网页链接"
        else -> truncateCodePoints(clean, MAX_INLINE_LABEL_CHARS)
    }
}

internal fun truncateCodePoints(
    text: String,
    maxCodePoints: Int,
    ellipsis: String = "…",
): String =
    if (text.length <= maxCodePoints || text.codePointCount(0, text.length) <= maxCodePoints) {
        text
    } else {
        text.substring(0, text.offsetByCodePoints(0, maxCodePoints)) + ellipsis
    }
