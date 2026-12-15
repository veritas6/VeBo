package com.weiboreopen.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

internal object EmojiMarkup {
    private val image = Regex("""<img(?=\s|/?>)(?:[^"'<>]++|"[^"]*"|'[^']*')*+>""", RegexOption.IGNORE_CASE)
    private val attribute = Regex("""\s+([^\s=<>/]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
    private val shortcode = Regex("""\[[^\[\]<>\r\n]{1,20}]""")

    fun emojis(
        text: String,
        loopbackOrigin: String?,
    ): Sequence<Emoji> =
        image.findAll(text).mapNotNull { match ->
            val attributes = attributes(match.value)
            val code = attributes["alt"]?.takeIf(shortcode::matches)
            val url = mediaUrl(attributes["src"]?.replace("&amp;", "&"), loopbackOrigin)
            if (code != null && url != null) Emoji(code, url) else null
        }

    fun asText(text: String): String =
        image.replace(text) { match ->
            attributes(match.value)["alt"]?.takeIf(shortcode::matches) ?: match.value
        }

    private fun attributes(tag: String): Map<String, String> =
        attribute.findAll(tag).associate { match ->
            val (name, doubleQuoted, singleQuoted) = match.destructured
            val unquoted = match.groupValues.last()
            val value = doubleQuoted.ifEmpty { singleQuoted.ifEmpty { unquoted } }
            name.lowercase() to value
        }
}

internal fun emojiText(value: JsonElement?): Sequence<String> =
    when (value) {
        is JsonObject ->
            sequenceOf(value.text("text"), value.text("longTextContent")).filterNotNull() +
                value.values.asSequence().flatMap(::emojiText)
        else -> value.rows.asSequence().flatMap(::emojiText)
    }
