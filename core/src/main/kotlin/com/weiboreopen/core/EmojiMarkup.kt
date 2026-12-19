package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

internal object EmojiMarkup {
    private val image = Regex("""<img(?=\s|/?>)(?:[^"'<>]++|"[^"]*"|'[^']*')*+>""", RegexOption.IGNORE_CASE)
    private val attribute = Regex("""\s+([^\s=<>/]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
    private val shortcode = Regex("""\[[^\[\]<>\r\n]{1,20}]""")

    fun emojis(
        text: String,
        loopbackOrigin: String?,
    ): Sequence<Emoji> {
        if ('<' !in text) return emptySequence()
        return image.findAll(text).mapNotNull { match ->
            val attributes = attributes(match.value)
            val code = attributes["alt"]?.takeIf(shortcode::matches)
            val url = mediaUrl(attributes["src"]?.replace("&amp;", "&"), loopbackOrigin)
            if (code != null && url != null) Emoji(code, url) else null
        }
    }

    fun collectEmojis(
        text: String,
        loopbackOrigin: String?,
        out: MutableMap<String, Emoji>,
    ) {
        if ('<' !in text) return
        for (match in image.findAll(text)) {
            val attributes = attributes(match.value)
            val code = attributes["alt"]?.takeIf(shortcode::matches)
            val url = code?.let { mediaUrl(attributes["src"]?.replace("&amp;", "&"), loopbackOrigin) }
            if (code != null && url != null) out[code] = Emoji(code, url)
        }
    }

    fun asText(text: String): String {
        if ('<' !in text) return text
        return image.replace(text) { match ->
            attributes(match.value)["alt"]?.takeIf(shortcode::matches) ?: match.value
        }
    }

    private fun attributes(tag: String): Map<String, String> =
        attribute.findAll(tag).associate { match ->
            val (name, doubleQuoted, singleQuoted) = match.destructured
            val unquoted = match.groupValues.last()
            val value = doubleQuoted.ifEmpty { singleQuoted.ifEmpty { unquoted } }
            name.lowercase() to value
        }
}

internal fun collectInlineEmojis(
    value: JsonElement?,
    loopbackOrigin: String?,
    out: MutableMap<String, Emoji>,
) {
    when (value) {
        is JsonObject -> {
            value.text("text")?.let { EmojiMarkup.collectEmojis(it, loopbackOrigin, out) }
            value.text("longTextContent")?.let { EmojiMarkup.collectEmojis(it, loopbackOrigin, out) }
            for (child in value.values) {
                if (child is JsonObject || child is JsonArray) {
                    collectInlineEmojis(child, loopbackOrigin, out)
                }
            }
        }
        is JsonArray -> {
            for (item in value) {
                if (item is JsonObject || item is JsonArray) {
                    collectInlineEmojis(item, loopbackOrigin, out)
                }
            }
        }
        else -> Unit
    }
}
