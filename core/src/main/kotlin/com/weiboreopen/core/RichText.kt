package com.weiboreopen.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Immutable
sealed interface TextSpan {
    val text: String

    @Immutable
    data class Plain(
        override val text: String,
    ) : TextSpan

    @Immutable
    data class Accent(
        override val text: String,
        val target: String? = null,
    ) : TextSpan

    @Immutable
    data class InlineEmoji(
        override val text: String,
        val url: String,
    ) : TextSpan
}

object RichText {
    private const val WEB_URL = """https?://[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+"""
    private val special =
        Regex("""\[[^\[\]\n]{1,20}\]|#[^#\n]+#|@[\p{L}\p{N}_-]+|$WEB_URL""")
    private val links = Regex(WEB_URL, RegexOption.IGNORE_CASE)
    private val lineBreak = Regex("""(?i)<br\s*/?>""")
    private val tag = Regex("<[^>]+>")
    private val entities = mapOf("&lt;" to "<", "&gt;" to ">", "&nbsp;" to " ", "&quot;" to "\"", "&amp;" to "&")
    private val trailingUrlPunctuation = setOf('.', ',', ';', ':', '!', '?')

    fun plainText(text: String): String = plainText(text, false)

    fun plainText(
        text: String,
        textIsRaw: Boolean,
    ): String =
        if (textIsRaw) {
            text
        } else {
            val stripped = tag.replace(lineBreak.replace(EmojiMarkup.asText(text), "\n"), "")
            entities.entries.fold(stripped) { value, (from, to) ->
                value.replace(from, to)
            }
        }

    suspend fun parse(
        text: String,
        emojis: Map<String, Emoji>,
        textIsRaw: Boolean = false,
    ): List<TextSpan> =
        withContext(Dispatchers.Default) {
            val clean = plainText(text, textIsRaw).trimEnd(::isTrailingBlank)
            buildList {
                var start = 0
                for (match in special.findAll(clean)) {
                    if (match.range.first > start) add(TextSpan.Plain(clean.substring(start, match.range.first)))
                    val token =
                        if (match.value.startsWith("http://") || match.value.startsWith("https://")) {
                            trimUrlToken(match.value)
                        } else {
                            match.value
                        }
                    val emoji = emojis[token]
                    add(
                        if (emoji != null) {
                            TextSpan.InlineEmoji(token, emoji.url)
                        } else {
                            TextSpan.Accent(token)
                        },
                    )
                    start = match.range.first + token.length
                }
                if (start < clean.length) add(TextSpan.Plain(clean.substring(start)))
            }
        }

    internal fun messageTokens(text: String): Sequence<MatchResult> = special.findAll(text)

    internal fun linksIn(text: String): List<Pair<Int, String>> =
        links.findAll(text).map { it.range.first to trimUrlToken(it.value) }.toList()

    private fun trimUrlToken(raw: String): String {
        var end = raw.length
        while (end > 0) {
            val last = raw[end - 1]
            val unbalancedParen = last == ')' && raw.countChar(')', end) > raw.countChar('(', end)
            val unbalancedBracket = last == ']' && raw.countChar(']', end) > raw.countChar('[', end)
            if (last in trailingUrlPunctuation || unbalancedParen || unbalancedBracket) {
                end--
            } else {
                break
            }
        }
        return raw.substring(0, end)
    }

    private fun String.countChar(
        target: Char,
        limit: Int,
    ): Int {
        var total = 0
        for (index in 0 until limit) {
            if (this[index] == target) total++
        }
        return total
    }

    private fun isTrailingBlank(ch: Char): Boolean =
        ch.isWhitespace() || ch == '\u200B' || ch == '\u200C' || ch == '\u200D' || ch == '\uFEFF'
}
