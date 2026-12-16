package com.weiboreopen.core

import androidx.compose.runtime.Immutable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Offsets refer to display text. Copy and cache retain the original message. */
@Immutable
data class DirectMessageLink(
    val start: Int,
    val end: Int,
    val url: String,
    val label: String,
)

private val anchor = Regex("""(?is)<a\s+([^<>]{1,2048})>(.*?)</a\s*>""")
private val href = Regex("""(?i)(?:^|\s)href\s*=\s*(?:"([^"]+)"|'([^']+)')""")
private val markup = Regex("""(?i)<(?:br\s*/?|/?(?:b|strong|em|i|p|div)|img\s+[^<>]+)>""")
private val paragraphEnd = Regex("""(?i)</(?:div|p)>""")

internal class MessageDisplay(
    raw: String,
) {
    private val embedded = mutableListOf<DirectMessageLink>()
    val body = if (raw.contains('<')) render(raw) else decodeEntities(raw)
    val links =
        (
            embedded +
                directMessageLinks(body).filter { plain ->
                    embedded.none { it.start < plain.end && plain.start < it.end }
                }
        ).sortedBy { it.start }

    private fun render(raw: String): String =
        buildString {
            var cursor = 0
            for (match in anchor.findAll(raw)) {
                append(fragment(raw.substring(cursor, match.range.first)))
                val attribute = href.find(match.groupValues[1])
                val url = attribute?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }
                val title = fragment(match.groupValues[2]).trim()
                val target =
                    url
                        ?.let { decodeEntities(it).toHttpUrlOrNull() }
                        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
                if (target == null) {
                    append(title)
                } else {
                    val start = length
                    val label = title.ifBlank { target.host }
                    append(label)
                    val address = target.newBuilder().scheme("https").build()
                    embedded.add(DirectMessageLink(start, length, address.toString(), label))
                }
                cursor = match.range.last + 1
            }
            append(fragment(raw.substring(cursor)))
        }.trimEnd('\n').ifBlank { raw }

    private fun fragment(text: String): String {
        val plain = paragraphEnd.replace(EmojiMarkup.asText(text), "\n")
        return decodeEntities(markup.replace(plain) { if (it.value.startsWith("<br", true)) "\n" else "" })
    }

    private fun decodeEntities(text: String): String =
        text
            .replace("&nbsp;", " ")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
}

internal fun directMessageLinks(text: String): List<DirectMessageLink> =
    RichText.linksIn(text).mapNotNull { (start, token) ->
        val parsed = token.toHttpUrlOrNull() ?: return@mapNotNull null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return@mapNotNull null
        val target = parsed.newBuilder().scheme("https").build()
        val label = if (target.host == "t.cn") "微博短链接" else "链接 · ${target.host}"
        DirectMessageLink(start, start + token.length, target.toString(), label)
    }

internal fun List<DirectMessageLink>.onlyLink(text: String): DirectMessageLink? =
    singleOrNull()?.takeIf { text.substring(0, it.start).isBlank() && text.substring(it.end).isBlank() }
