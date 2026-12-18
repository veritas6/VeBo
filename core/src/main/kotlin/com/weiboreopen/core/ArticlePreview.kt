package com.weiboreopen.core

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Immutable
@Serializable
data class ArticlePreview(
    val title: String,
    val url: String,
    val id: String,
    val cover: String? = null,
    val thumbnail: String? = null,
    val shortUrl: String? = null,
) {
    fun sameArticle(other: ArticlePreview?): Boolean = id == other?.id || url == other?.url
}

internal fun ArticlePreview?.mergeArticle(previous: ArticlePreview?): ArticlePreview? =
    when {
        this == null -> previous
        previous == null || !sameArticle(previous) -> this
        else ->
            copy(
                cover = cover ?: previous.cover,
                thumbnail = thumbnail ?: previous.thumbnail,
                shortUrl = shortUrl ?: previous.shortUrl,
            )
    }

private val articlePath = Regex("""/(?:article/(?:m/)?show/id|show/id|p)/([0-9]+)/?""")
private val articleHosts = setOf("weibo.com", "www.weibo.com", "m.weibo.com", "article.weibo.com", "card.weibo.com")
private val queryPaths = setOf("/ttarticle/p/show", "/ttarticle/x/m/show", "/article/h5/show", "/article/show")
private val shortLink = Regex("""https?://t\.cn/[A-Za-z0-9_-]+""", RegexOption.IGNORE_CASE)
private val tailBoundaryChars = setOf('。', '！', '？', '；', '）', '】', '」', '』', '》')

internal fun articleId(raw: String?): String? {
    val link = raw?.trim()?.let { if (it.startsWith("//")) "https:$it" else it }?.toHttpUrlOrNull() ?: return null
    val clean = link.username.isEmpty() && link.password.isEmpty() && link.port == HttpUrl.defaultPort(link.scheme)
    return if (clean) extractArticleIdFromUrl(link).validCreatedId() else null
}

private fun extractArticleIdFromUrl(link: HttpUrl): String? {
    val path = link.encodedPath
    return when {
        link.host in articleHosts -> extractFromArticleHost(link, path)
        link.host == "m.weibo.cn" && path.startsWith("/p/230940") -> articlePath.matchEntire(path)?.groupValues?.get(1)
        link.host == "media.weibo.cn" && path == "/article" -> extractMediaWeiboArticleId(link)
        else -> null
    }
}

private fun extractFromArticleHost(
    link: HttpUrl,
    path: String,
): String? =
    when {
        path in queryPaths -> link.queryParameterValues("id").singleOrNull()
        path.startsWith("/p/") ->
            articlePath
                .matchEntire(path)
                ?.groupValues
                ?.get(1)
                ?.takeIf { it.startsWith("230940") }
        else -> articlePath.matchEntire(path)?.groupValues?.get(1)
    }

private fun extractMediaWeiboArticleId(link: HttpUrl): String? =
    (
        link.queryParameterValues("id").singleOrNull()
            ?: link.queryParameterValues("object_id").singleOrNull()?.substringAfterLast(':')
    )?.takeIf { it.startsWith("230940") }

internal fun Map<String, JsonElement>.articleType(): Boolean =
    listOf("type", "object_type").any { text(it)?.lowercase() in setOf("article", "ttarticle") }

/** Narrow check used exclusively before video extraction so non-article cards never swallow videos. */
internal fun Map<String, JsonElement>.isArticlePage(): Boolean = articleType() || targetId() != null

private fun Map<String, JsonElement>.targetId(): String? =
    listOf("page_url", "long_url", "ori_url", "h5_target_url", "url").firstNotNullOfOrNull { articleId(text(it)) }

private fun Map<String, JsonElement>.objectId(): String? =
    listOf("page_id", "object_id").firstNotNullOfOrNull { text(it)?.substringAfterLast(':').validCreatedId() }

private fun Map<String, JsonElement>.previewTitle(): String? =
    listOf("content1", "page_title", "title", "url_title").firstNotNullOfOrNull { key ->
        text(key)?.let(RichText::plainText)?.trim()?.takeIf(String::isNotEmpty)
    }

private fun Map<String, JsonElement>.declaredId(): String? {
    val landing = text("page_url") ?: text("url")
    val canInfer = landing == null || shortLink.matches(landing)
    return objectId()?.takeIf { canInfer && it.startsWith("230940") && articleType() }
}

internal fun Map<String, JsonElement>.shortTarget(): String? =
    listOf("short_url", "page_url", "url").firstNotNullOfOrNull { text(it)?.takeIf(shortLink::matches) }

internal fun Map<String, JsonElement>.extractCover(origin: String?): Pair<String?, String?> {
    val picture = this["page_pic"].fields
    val cover =
        listOf(
            text("page_pic"),
            picture.text("url"),
            picture["largest"].fields.text("url"),
            picture["large"].fields.text("url"),
            picture["mw2000"].fields.text("url"),
            picture["original"].fields.text("url"),
            text("pic_bg_new"),
        ).firstNotNullOfOrNull { mediaUrl(it, origin) }
    val thumbnail =
        listOf(
            picture["bmiddle"].fields.text("url"),
            picture["thumbnail"].fields.text("url"),
            picture.text("thumbnail"),
        ).firstNotNullOfOrNull { mediaUrl(it, origin) }
    return cover to thumbnail
}

internal fun Map<String, JsonElement>.articlePreview(
    origin: String?,
    urlStructEntries: List<JsonElement>? = null,
): ArticlePreview? {
    val page = this["page_info"].fields
    val links = (urlStructEntries ?: (this["url_struct"] ?: this["urlStruct"]).rows).map { it.fields }
    val pageShort = page.shortTarget()
    val direct = page.targetId()
    val declared = page.declaredId()?.takeUnless { links.hasExternalLandingFor(it, pageShort, origin) }
    val id = direct ?: declared ?: links.mapNotNull { it.targetId() }.distinct().singleOrNull() ?: return null
    val matching = links.matchingArticleLinks(id, pageShort)
    val usePage = direct == id || declared == id || (page.articleType() && page.objectId() == null)
    val source = if (usePage) page else emptyMap()
    val title = source.previewTitle() ?: matching.firstNotNullOfOrNull { it.previewTitle() }
    return title?.let { source.preview(it, id, origin, matching, links) }
}

private fun List<Map<String, JsonElement>>.hasExternalLandingFor(
    declaredId: String,
    pageShort: String?,
    origin: String?,
): Boolean =
    any { link ->
        val related =
            link.objectId() == declaredId || (pageShort != null && link.shortTarget().matchesShortUrl(pageShort))
        val externalTarget = link.externalLandingUrl(origin)
        related && externalTarget != null && articleId(externalTarget) == null
    }

private fun Map<String, JsonElement>.externalLandingUrl(origin: String?): String? =
    listOf("long_url", "ori_url", "h5_target_url", "page_url", "url")
        .firstNotNullOfOrNull { validWebUrl(text(it), origin) }
        ?.takeUnless { it.host.equals("t.cn", ignoreCase = true) }
        ?.toString()

private fun List<Map<String, JsonElement>>.matchingArticleLinks(
    id: String,
    pageShort: String?,
): List<Map<String, JsonElement>> =
    filter { link ->
        val linkTarget = link.targetId()
        linkTarget == id ||
            (link.objectId() == id && (linkTarget == null || linkTarget == id)) ||
            (pageShort != null && link.shortTarget().matchesShortUrl(pageShort) && linkTarget == null)
    }

private fun Map<String, JsonElement>.preview(
    title: String,
    id: String,
    origin: String?,
    matching: List<Map<String, JsonElement>>,
    links: List<Map<String, JsonElement>>,
): ArticlePreview {
    val (pageCover, pageThumb) = extractCover(origin)
    val linkCovers = matching.map { it.extractCover(origin) }
    val cover = pageCover ?: linkCovers.firstNotNullOfOrNull { it.first }
    val thumbnail = pageThumb ?: linkCovers.firstNotNullOfOrNull { it.second }
    val shortCandidates =
        (matching.mapNotNull { it.shortTarget() } + listOfNotNull(shortTarget()))
            .distinctBy { it.tcnShortCode() ?: it }
    val alias =
        shortCandidates.singleOrNull()?.takeIf { candidate ->
            links
                .filter { it.text("short_url").matchesShortUrl(candidate) }
                .all { it.targetId() == null || it.targetId() == id }
        }
    return ArticlePreview(
        title = title,
        url = "https://weibo.com/ttarticle/p/show?id=$id",
        id = id,
        cover = cover,
        thumbnail = thumbnail,
        shortUrl = alias,
    )
}

fun List<TextSpan>.articleDisplaySpans(article: ArticlePreview?): List<TextSpan> =
    previewDisplaySpans(article = article, linkPreview = null, urlCards = emptyList(), originalLinkCount = null)

fun List<TextSpan>.previewDisplaySpans(
    article: ArticlePreview?,
    linkPreview: LinkPreview?,
    urlCards: List<UrlCard> = emptyList(),
    originalLinkCount: Int? = null,
): List<TextSpan> {
    val hidden = hideMatchedTailLink(article, linkPreview, originalLinkCount)
    return if (urlCards.isEmpty()) hidden else hidden.applyInlineLinkLabels(urlCards)
}

private fun List<TextSpan>.hideMatchedTailLink(
    article: ArticlePreview?,
    linkPreview: LinkPreview?,
    originalLinkCount: Int?,
): List<TextSpan> {
    val tail = (lastOrNull() as? TextSpan.Accent)?.text
    val canHide =
        (article != null || linkPreview != null) &&
            tail != null &&
            (originalLinkCount == null || originalLinkCount <= 1) &&
            tailMatchesPreview(tail, article, linkPreview)
    val separator = (getOrNull(lastIndex - 1) as? TextSpan.Plain)?.text.orEmpty()
    val lastChar = separator.lastOrNull()
    val validBoundary = lastChar != null && (lastChar.isWhitespace() || lastChar in tailBoundaryChars)
    return when {
        !canHide -> this
        size == 1 -> emptyList()
        !validBoundary || RichText.linksIn(dropLast(1).joinToString("") { it.text }).isNotEmpty() -> this
        else -> dropLast(2) + listOfNotNull(separator.trimEnd().takeIf(String::isNotEmpty)?.let(TextSpan::Plain))
    }
}

private fun tailMatchesPreview(
    tail: String,
    article: ArticlePreview?,
    linkPreview: LinkPreview?,
): Boolean =
    when {
        article != null -> tail.matchesShortUrl(article.shortUrl) || articleId(tail) == article.id
        linkPreview != null ->
            tail.matchesShortUrl(linkPreview.shortUrl) || normalizeWebUrlString(tail) == linkPreview.url
        else -> false
    }
