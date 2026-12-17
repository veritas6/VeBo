package com.weiboreopen.core

import java.util.zip.CRC32

private const val CDN_SHARD_MASK = 3L
private const val CDN_FAMILY_INDEX = 9
private const val IMAGE_FORMAT_INDEX = 21
internal val picturePid = Regex("[A-Za-z0-9]{9}[wy][A-Za-z0-9]{22,54}")

// The web client shards picture IDs across four CDN hosts using the low two CRC32 bits.
internal fun pictureCdnUrl(id: String): String? {
    if (!picturePid.matches(id)) return null
    val shard = 1 + (CRC32().apply { update(id.toByteArray()) }.value and CDN_SHARD_MASK)
    val prefix = if (id[CDN_FAMILY_INDEX] == 'w') "ww" else "wx"
    val extension = if (id[IMAGE_FORMAT_INDEX] == 'g') "gif" else "jpg"
    return mediaUrl("https://$prefix$shard.sinaimg.cn/large/$id.$extension")
}

internal data class CommentBody(
    val text: String,
    val pictures: List<String>,
)

private val mediaAnchor =
    Regex("""<a\b[^>]*?\bhref\s*=\s*["'](?:https?:)?//(t\.cn/\w+)["'][^>]*>.*?</a>""", RegexOption.DOT_MATCHES_ALL)
private val shortLink = Regex("""(?<![\w/])https?://(t\.cn/\w+)(?![\w/?#-])""")

internal fun String.withoutMediaLinks(
    links: Set<String>,
    html: Boolean,
): String {
    if (links.isEmpty()) return this

    fun removeResolved(match: MatchResult) = if (match.groupValues[1] in links) "" else match.value

    val content = if (html) mediaAnchor.replace(this, ::removeResolved) else this
    return shortLink.replace(content, ::removeResolved).trimEnd()
}
