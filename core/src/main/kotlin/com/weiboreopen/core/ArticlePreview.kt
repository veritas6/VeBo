package com.weiboreopen.core

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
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
private val queryPaths = setOf("/ttarticle/p/show", "/article/h5/show", "/article/show")
private val shortLink = Regex("""https?://t\.cn/[A-Za-z0-9_-]+""")

internal fun articleId(raw: String?): String? {
    val link = raw?.let { if (it.startsWith("//")) "https:$it" else it }?.toHttpUrlOrNull() ?: return null
    val allowed = link.host in articleHosts && link.port == okhttp3.HttpUrl.defaultPort(link.scheme)
    val clean = link.username.isEmpty() && link.password.isEmpty()
    val path = link.encodedPath
    val id =
        when {
            !allowed || !clean -> null
            path in queryPaths -> link.queryParameterValues("id").singleOrNull()
            path.startsWith("/p/") && !path.startsWith("/p/230940") -> null
            else -> articlePath.matchEntire(path)?.groupValues?.get(1)
        }
    return id.validCreatedId()
}

internal fun Map<String, JsonElement>.articleType(): Boolean =
    listOf("type", "object_type").any { text(it)?.lowercase() in setOf("article", "ttarticle") }

private fun Map<String, JsonElement>.targetId(): String? =
    listOf("page_url", "long_url", "ori_url", "url").firstNotNullOfOrNull { articleId(text(it)) }

internal fun Map<String, JsonElement>.isArticlePage(): Boolean = articleType() || targetId() != null

private fun Map<String, JsonElement>.objectId(): String? =
    listOf("page_id", "object_id").firstNotNullOfOrNull { text(it)?.substringAfterLast(':').validCreatedId() }

private fun Map<String, JsonElement>.title(): String? {
    val raw = text("page_title") ?: text("title") ?: text("url_title")
    return raw?.let(RichText::plainText)?.trim()?.takeIf(String::isNotEmpty)
}

private fun Map<String, JsonElement>.declaredId(): String? {
    val landing = text("page_url") ?: text("url")
    val canInfer = landing == null || shortLink.matches(landing)
    return objectId()?.takeIf { canInfer && it.startsWith("230940") && articleType() }
}

private fun Map<String, JsonElement>.shortTarget(): String? =
    listOf("short_url", "page_url", "url").firstNotNullOfOrNull { text(it)?.takeIf(shortLink::matches) }

internal fun Map<String, JsonElement>.articlePreview(origin: String?): ArticlePreview? {
    val page = this["page_info"].fields
    val links = (this["url_struct"] ?: this["urlStruct"]).rows.map { it.fields }
    val linked = links.mapNotNull { it.targetId() }.distinct().singleOrNull()
    val direct = page.targetId()
    val declared = page.declaredId()
    val id = direct ?: declared ?: linked ?: return null
    val matching = links.filter { it.targetId() == id }
    val usePage = direct == id || declared == id || (page.articleType() && page.objectId() == null)
    val source = if (usePage) page else emptyMap()
    val title = source.title() ?: matching.firstNotNullOfOrNull { it.title() }
    return title?.let { source.preview(it, id, origin, matching, links) }
}

private fun Map<String, JsonElement>.preview(
    title: String,
    id: String,
    origin: String?,
    matching: List<Map<String, JsonElement>>,
    links: List<Map<String, JsonElement>>,
): ArticlePreview {
    val source = if ("page_pic" in this) this else matching.firstOrNull { "page_pic" in it }.orEmpty()
    val picture = source["page_pic"].fields
    val cover = source.text("page_pic") ?: picture.text("url") ?: picture["large"].fields.text("url")
    val short = (matching.mapNotNull { it.shortTarget() } + listOfNotNull(shortTarget())).distinct()
    val alias =
        short.singleOrNull()?.takeIf { candidate ->
            links.filter { it.text("short_url") == candidate }.all { it.targetId() == id }
        }
    return ArticlePreview(
        title = title,
        url = "https://weibo.com/ttarticle/p/show?id=$id",
        id = id,
        cover = mediaUrl(cover, origin),
        thumbnail = mediaUrl(picture["bmiddle"].fields.text("url") ?: picture.text("thumbnail"), origin),
        shortUrl = alias,
    )
}

fun List<TextSpan>.articleDisplaySpans(article: ArticlePreview?): List<TextSpan> {
    val tail = (lastOrNull() as? TextSpan.Accent)?.text
    if (article == null || tail == null) return this
    val separator = (getOrNull(lastIndex - 1) as? TextSpan.Plain)?.text.orEmpty()
    val matches = tail == article.shortUrl || articleId(tail) == article.id
    return when {
        !matches -> this
        size == 1 -> emptyList()
        separator.lastOrNull()?.isWhitespace() != true -> this
        RichText.linksIn(dropLast(1).joinToString("") { it.text }).isNotEmpty() -> this
        else -> dropLast(2) + listOfNotNull(separator.trimEnd().takeIf(String::isNotEmpty)?.let(TextSpan::Plain))
    }
}
