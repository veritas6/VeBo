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
    private const val MAX_EMOJI_INNER_LEN = 20
    private const val INLINE_PARSE_CHAR_LIMIT = 2_048
    private const val WEB_URL = """https?://[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+"""
    private val special = Regex("""\[[^\[\]\n]{1,20}\]|#[^#\n]+#|@[\p{L}\p{N}_-]+|$WEB_URL""")

    fun plainText(text: String): String = plainText(text, false)

    fun plainText(
        text: String,
        textIsRaw: Boolean,
    ): String {
        val hasTag = !textIsRaw && '<' in text
        val hasAmp = !textIsRaw && '&' in text
        val stripped =
            if (hasTag) {
                val withEmoji = EmojiMarkup.asText(text)
                if ('<' in withEmoji) stripHtmlTagsFast(withEmoji) else withEmoji
            } else {
                text
            }
        return if (!textIsRaw && (hasAmp || '&' in stripped)) decodeBasicEntities(stripped) else stripped
    }

    suspend fun parse(
        text: String,
        emojis: Map<String, Emoji>,
        textIsRaw: Boolean = false,
    ): List<TextSpan> =
        if (text.length <= INLINE_PARSE_CHAR_LIMIT) {
            parseSync(text, emojis, textIsRaw)
        } else {
            withContext(Dispatchers.Default) { parseSync(text, emojis, textIsRaw) }
        }

    internal fun parseSync(
        text: String,
        emojis: Map<String, Emoji>,
        textIsRaw: Boolean = false,
    ): List<TextSpan> {
        val clean = plainText(text, textIsRaw).trimEnd(::isTrailingBlank)
        if (clean.isEmpty()) return emptyList()
        val spans = ArrayList<TextSpan>()
        var plainStart = 0
        var i = 0
        while (i < clean.length) {
            val ch = clean[i]
            val tokenEnd = matchSpecialToken(clean, i, ch)
            if (tokenEnd > i) {
                if (i > plainStart) spans.add(TextSpan.Plain(clean.substring(plainStart, i)))
                val rawToken = clean.substring(i, tokenEnd)
                val token = if (ch == 'h' && rawToken.startsWith("http")) trimUrlToken(rawToken) else rawToken
                val emoji = if (ch == '[') emojis[token] else null
                spans.add(if (emoji != null) TextSpan.InlineEmoji(token, emoji.url) else TextSpan.Accent(token))
                i += token.length
                plainStart = i
            } else {
                i++
            }
        }
        if (plainStart < clean.length) spans.add(TextSpan.Plain(clean.substring(plainStart)))
        return spans
    }

    internal fun messageTokens(text: String): Sequence<MatchResult> = special.findAll(text)

    internal fun linksIn(text: String): List<Pair<Int, String>> {
        if (text.length < MIN_HTTP_LEN) return emptyList()
        val result = ArrayList<Pair<Int, String>>()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            val end = if (ch == 'h' || ch == 'H') matchUrlEnd(text, i, ignoreCase = true) else -1
            if (end > i) {
                result.add(i to trimUrlToken(text.substring(i, end)))
                i = end
            } else {
                i++
            }
        }
        return result
    }

    private fun matchSpecialToken(
        text: String,
        start: Int,
        first: Char,
    ): Int =
        when (first) {
            '[' -> matchEmojiBracket(text, start)
            '#' -> matchHashtag(text, start)
            '@' -> matchMention(text, start)
            'h' -> matchUrlEnd(text, start, ignoreCase = false)
            else -> -1
        }

    private fun matchEmojiBracket(
        text: String,
        start: Int,
    ): Int {
        val maxEnd = minOf(text.length - 1, start + MAX_EMOJI_INNER_LEN + 1)
        var j = start + 1
        var matched = -1
        while (j <= maxEnd && matched < 0) {
            val c = text[j]
            when (c) {
                ']' -> matched = if (j > start + 1) j + 1 else 0
                '[', '\n' -> matched = 0
                else -> j++
            }
        }
        return if (matched > 0) matched else -1
    }

    private fun matchHashtag(
        text: String,
        start: Int,
    ): Int {
        var j = start + 1
        var matched = -1
        while (j < text.length && matched < 0) {
            val c = text[j]
            when (c) {
                '#' -> matched = if (j > start + 1) j + 1 else 0
                '\n' -> matched = 0
                else -> j++
            }
        }
        return if (matched > 0) matched else -1
    }

    private fun matchMention(
        text: String,
        start: Int,
    ): Int {
        var j = start + 1
        while (j < text.length) {
            val cp = text.codePointAt(j)
            val isMentionChar = cp == '_'.code || cp == '-'.code || Character.isLetter(cp) || isUnicodeNumber(cp)
            if (!isMentionChar) break
            j += Character.charCount(cp)
        }
        return if (j > start + 1) j else -1
    }

    private fun isUnicodeNumber(cp: Int): Boolean {
        val type = Character.getType(cp)
        return type == Character.DECIMAL_DIGIT_NUMBER.toInt() ||
            type == Character.LETTER_NUMBER.toInt() ||
            type == Character.OTHER_NUMBER.toInt()
    }

    private fun matchUrlEnd(
        text: String,
        start: Int,
        ignoreCase: Boolean,
    ): Int {
        val prefixLen =
            when {
                text.regionMatches(start, "https://", 0, HTTPS_PREFIX_LEN, ignoreCase) -> HTTPS_PREFIX_LEN
                text.regionMatches(start, "http://", 0, HTTP_PREFIX_LEN, ignoreCase) -> HTTP_PREFIX_LEN
                else -> return -1
            }
        var j = start + prefixLen
        while (j < text.length && isUrlChar(text[j])) j++
        return if (j > start + prefixLen) j else -1
    }

    private fun isUrlChar(c: Char): Boolean {
        val code = c.code
        return code < URL_CHAR_TABLE.size && URL_CHAR_TABLE[code]
    }

    private fun stripHtmlTagsFast(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val close = if (text[i] == '<') text.indexOf('>', i + 1) else -1
            if (close > i + 1) {
                if (isBrTag(text, i, close)) out.append('\n')
                i = close + 1
            } else {
                out.append(text[i++])
            }
        }
        return out.toString()
    }

    private fun isBrTag(
        text: String,
        open: Int,
        close: Int,
    ): Boolean {
        val matchesName =
            close - open >= MIN_BR_TAG_SPAN &&
                text[open + 1].equals('b', ignoreCase = true) &&
                text[open + 2].equals('r', ignoreCase = true)
        if (!matchesName) return false
        var p = open + BR_TAG_AFTER_NAME
        while (p < close && text[p].isWhitespace()) p++
        if (p < close && text[p] == '/') p++
        return p == close
    }

    // Preserves exact replacement order: &lt; -> &gt; -> &nbsp; -> &quot; -> &amp;
    private fun decodeBasicEntities(text: String): String {
        val stage1 = replaceNamedEntities(text)
        return if ("&amp;" in stage1) stage1.replace("&amp;", "&") else stage1
    }

    private fun replaceNamedEntities(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val step = if (text[i] == '&') appendEntityOrAmp(text, i, out) else 0
            if (step > 0) {
                i += step
            } else {
                out.append(text[i++])
            }
        }
        return out.toString()
    }

    private fun appendEntityOrAmp(
        text: String,
        index: Int,
        out: StringBuilder,
    ): Int =
        when {
            text.startsWith("&lt;", index) -> LEN_LT_GT.also { out.append('<') }
            text.startsWith("&gt;", index) -> LEN_LT_GT.also { out.append('>') }
            text.startsWith("&nbsp;", index) -> LEN_NBSP_QUOT.also { out.append(' ') }
            text.startsWith("&quot;", index) -> LEN_NBSP_QUOT.also { out.append('"') }
            else -> 0
        }

    private fun trimUrlToken(raw: String): String {
        if (raw.isEmpty() || !isTrimmableUrlTail(raw.last())) return raw
        val counts = countBrackets(raw)
        var end = raw.length
        while (end > 0 && canTrimTailChar(raw[end - 1], counts)) end--
        return if (end == raw.length) raw else raw.substring(0, end)
    }

    private fun isTrimmableUrlTail(ch: Char): Boolean = isTrailingUrlPunctuation(ch) || ch == ')' || ch == ']'

    private fun countBrackets(raw: String): IntArray {
        val counts = IntArray(BRACKET_COUNTER_SLOTS)
        for (k in raw.indices) {
            when (raw[k]) {
                '(' -> counts[SLOT_OPEN_PAREN]++
                ')' -> counts[SLOT_CLOSE_PAREN]++
                '[' -> counts[SLOT_OPEN_BRACKET]++
                ']' -> counts[SLOT_CLOSE_BRACKET]++
            }
        }
        return counts
    }

    private fun canTrimTailChar(
        last: Char,
        counts: IntArray,
    ): Boolean =
        when {
            isTrailingUrlPunctuation(last) -> true
            last == ')' && counts[SLOT_CLOSE_PAREN] > counts[SLOT_OPEN_PAREN] -> {
                counts[SLOT_CLOSE_PAREN]--
                true
            }
            last == ']' && counts[SLOT_CLOSE_BRACKET] > counts[SLOT_OPEN_BRACKET] -> {
                counts[SLOT_CLOSE_BRACKET]--
                true
            }
            else -> false
        }

    private fun isTrailingUrlPunctuation(ch: Char): Boolean =
        ch == '.' || ch == ',' || ch == ';' || ch == ':' || ch == '!' || ch == '?'

    private fun isTrailingBlank(ch: Char): Boolean =
        ch.isWhitespace() || ch == '\u200B' || ch == '\u200C' || ch == '\u200D' || ch == '\uFEFF'

    private const val MIN_HTTP_LEN = 8
    private const val HTTP_PREFIX_LEN = 7
    private const val HTTPS_PREFIX_LEN = 8
    private const val MIN_BR_TAG_SPAN = 3
    private const val BR_TAG_AFTER_NAME = 3
    private const val LEN_LT_GT = 4
    private const val LEN_NBSP_QUOT = 6
    private const val BRACKET_COUNTER_SLOTS = 4
    private const val SLOT_OPEN_PAREN = 0
    private const val SLOT_CLOSE_PAREN = 1
    private const val SLOT_OPEN_BRACKET = 2
    private const val SLOT_CLOSE_BRACKET = 3

    private val URL_CHAR_TABLE =
        BooleanArray(128).apply {
            val allowed =
                "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~:/?#[]@!$&'()*+,;=%"
            for (ch in allowed) this[ch.code] = true
        }
}
