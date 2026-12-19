package com.weiboreopen.core

import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

internal data class HtmlMediaHints(
    val pictureLinks: List<Pair<String, String>>,
    val videoCards: List<UrlCard>,
) {
    companion object {
        val EMPTY = HtmlMediaHints(emptyList(), emptyList())
    }
}

internal data class ParsedHtmlAnchor(
    val href: String,
    val hasHref: Boolean,
    val dataPid: String,
    val hasUsercard: Boolean,
    val text: String,
)

private const val COMPIC_PATH_PREFIX = "/h5/comment/compic_id/"
private const val ANCHOR_CLOSE_LEN = 4
private const val ANCHOR_CLOSE_TAG_OFFSET = 3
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
    val origin = parseLoopbackOrigin(loopbackOrigin)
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

internal fun parseHtmlAnchors(html: String?): List<ParsedHtmlAnchor> =
    if (html.isNullOrBlank() || !containsAnchorTag(html)) {
        emptyList()
    } else {
        SimpleAnchorScanner.parse(html) ?: parseAnchorsWithJsoup(html)
    }

internal fun htmlAnchorShortUrls(
    html: String?,
    preParsedAnchors: List<ParsedHtmlAnchor>? = null,
): Set<String> {
    val anchors = preParsedAnchors ?: parseHtmlAnchors(html)
    if (anchors.isEmpty()) return emptySet()
    return anchors
        .filter { it.hasHref && !it.isMentionOrTopic() }
        .mapNotNullTo(mutableSetOf()) { anchor ->
            anchor.href.mediaShortUrl() ?: anchor.href.substringAfter("//", "").takeIf(String::isNotBlank)
        }
}

internal fun htmlMediaHints(
    fields: Map<String, JsonElement>,
    loopbackOrigin: String?,
    preParsedAnchors: List<ParsedHtmlAnchor>? = null,
): HtmlMediaHints {
    val anchors =
        (preParsedAnchors ?: parseHtmlAnchors(fields.text("text")))
            .filterNot(ParsedHtmlAnchor::isMentionOrTopic)
    if (anchors.isEmpty()) return HtmlMediaHints.EMPTY
    val rawText = fields.text("text_raw")
    return if (rawText != null) {
        pairedHtmlHints(rawText, anchors, loopbackOrigin)
    } else {
        htmlOnlyHints(anchors, loopbackOrigin)
    }
}

private fun pairedHtmlHints(
    rawText: String,
    anchors: List<ParsedHtmlAnchor>,
    loopbackOrigin: String?,
): HtmlMediaHints {
    val rawUrls = RichText.linksIn(rawText).map { it.second }
    val pictures = ArrayList<Pair<String, String>>()
    val videos = ArrayList<UrlCard>()
    val positional = anchors.size == rawUrls.size
    anchors.forEachIndexed { index, anchor ->
        val shortKey = anchor.href.mediaShortUrl() ?: if (positional) rawUrls[index].mediaShortUrl() else null
        if (shortKey != null) {
            val image = anchorPictureUrl(anchor, loopbackOrigin)
            if (image != null) {
                pictures += shortKey to image
            } else {
                videoCardFromAnchor(anchor, shortKey)?.let(videos::add)
            }
        }
    }
    return if (pictures.isEmpty() && videos.isEmpty()) HtmlMediaHints.EMPTY else HtmlMediaHints(pictures, videos)
}

private fun videoCardFromAnchor(
    anchor: ParsedHtmlAnchor,
    shortKey: String,
): UrlCard? {
    val normalizedHref = normalizedHttpsLink(anchor.href)
    val targetId = normalizedHref?.videoTargetId()
    return if (normalizedHref != null && targetId != null) {
        UrlCard(anchor.text.ifBlank { normalizedHref }, normalizedHref, "https://$shortKey", targetId)
    } else {
        null
    }
}

private fun htmlOnlyHints(
    anchors: List<ParsedHtmlAnchor>,
    loopbackOrigin: String?,
): HtmlMediaHints {
    val pictures =
        anchors.mapNotNull { anchor ->
            val image = anchorPictureUrl(anchor, loopbackOrigin)
            val key = anchor.href.mediaShortUrl() ?: anchor.href.substringAfter("//", "").takeIf(String::isNotBlank)
            if (image != null && key != null) key to image else null
        }
    return if (pictures.isEmpty()) HtmlMediaHints.EMPTY else HtmlMediaHints(pictures, emptyList())
}

private fun anchorPictureUrl(
    anchor: ParsedHtmlAnchor,
    loopbackOrigin: String?,
): String? =
    pictureUrlFromLink(anchor.href, loopbackOrigin)
        ?: anchor.dataPid.takeIf(String::isNotEmpty)?.let(::pictureCdnUrl)

private fun ParsedHtmlAnchor.isMentionOrTopic(): Boolean =
    hasUsercard ||
        href.startsWith("/n/") ||
        href.contains("://weibo.com/n/") ||
        href.contains("://m.weibo.cn/n/") ||
        href.contains("s.weibo.com/weibo") ||
        text.startsWith("@") ||
        (text.startsWith("#") && text.endsWith("#") && text.length > 2)

internal fun normalizedHttpsLink(raw: String): String? {
    val parsed =
        httpCandidate(raw)
            ?.toHttpUrlOrNull()
            ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
            ?: return null
    return if (parsed.isHttps) {
        parsed.toString()
    } else {
        parsed
            .newBuilder()
            .scheme("https")
            .build()
            .toString()
    }
}

private fun containsAnchorTag(html: String): Boolean {
    var idx = html.indexOf('<')
    var found = false
    while (idx >= 0 && idx + 1 < html.length && !found) {
        found = isAnchorStart(html, idx)
        idx = html.indexOf('<', idx + 1)
    }
    return found
}

private fun isAnchorStart(
    html: String,
    lt: Int,
): Boolean {
    val next = html.getOrNull(lt + 1)
    val after = html.getOrNull(lt + 2)
    val isA = next == 'a' || next == 'A'
    val validAfter = after == null || after == '>' || after == '/' || after.isWhitespace()
    return isA && validAfter
}

private object SimpleAnchorScanner {
    private class AttrBag {
        var href = ""
        var hasHref = false
        var dataPid = ""
        var hasUsercard = false
    }

    fun parse(html: String): List<ParsedHtmlAnchor>? {
        if ("<!--" in html || "&" in html) return null
        val out = ArrayList<ParsedHtmlAnchor>()
        var i = 0
        var valid = true
        while (i < html.length && valid) {
            val lt = html.indexOf('<', i)
            if (lt < 0 || lt + 1 >= html.length) {
                i = html.length
            } else if (isAnchorStart(html, lt)) {
                val parsed = parseOne(html, lt)
                valid = parsed != null
                if (parsed != null) {
                    out.add(parsed.first)
                    i = parsed.second
                }
            } else {
                i = lt + 1
            }
        }
        return if (valid) out else null
    }

    private fun parseOne(
        html: String,
        start: Int,
    ): Pair<ParsedHtmlAnchor, Int>? {
        val attrs = AttrBag()
        val bodyStart = parseOpenTag(html, start + 2, attrs)
        val closeIdx = if (bodyStart >= 0) findAnchorClose(html, bodyStart) else -1
        val text = if (closeIdx >= 0) extractInnerText(html, bodyStart, closeIdx) else null
        return text?.let {
            ParsedHtmlAnchor(attrs.href, attrs.hasHref, attrs.dataPid, attrs.hasUsercard, it) to
                (closeIdx + ANCHOR_CLOSE_LEN)
        }
    }

    private fun parseOpenTag(
        html: String,
        start: Int,
        attrs: AttrBag,
    ): Int {
        var p = start
        var endPos = -1
        var failed = false
        while (p < html.length && endPos < 0 && !failed) {
            p = skipSpaces(html, p)
            if (p >= html.length || html[p] == '/') {
                failed = true
            } else if (html[p] == '>') {
                endPos = p + 1
            } else {
                p = readAttribute(html, p, attrs)
                if (p < 0) failed = true
            }
        }
        return endPos
    }

    private fun readAttribute(
        html: String,
        start: Int,
        attrs: AttrBag,
    ): Int {
        val nameEnd = scanAttrNameEnd(html, start)
        if (nameEnd <= start || nameEnd >= html.length || html[nameEnd] == '<') return -1
        val name = html.substring(start, nameEnd)
        val afterName = skipSpaces(html, nameEnd)
        val parsed =
            if (afterName < html.length && html[afterName] == '=') {
                readAttrValue(html, skipSpaces(html, afterName + 1))
            } else {
                "" to afterName
            }
        return if (parsed == null) {
            -1
        } else {
            recordAttr(name, parsed.first, attrs)
            parsed.second
        }
    }

    private fun readAttrValue(
        html: String,
        start: Int,
    ): Pair<String, Int>? {
        if (start >= html.length) return null
        val q = html[start]
        return if (q == '"' || q == '\'') {
            val end = html.indexOf(q, start + 1)
            if (end < 0) null else html.substring(start + 1, end) to (end + 1)
        } else {
            var p = start
            while (p < html.length && isUnquotedValueChar(html[p])) p++
            html.substring(start, p) to p
        }
    }

    private fun recordAttr(
        name: String,
        value: String,
        attrs: AttrBag,
    ) {
        when {
            name.equals("href", ignoreCase = true) && !attrs.hasHref -> {
                attrs.href = value.trim()
                attrs.hasHref = true
            }
            name.equals("data-pid", ignoreCase = true) && attrs.dataPid.isEmpty() -> attrs.dataPid = value.trim()
            name.equals("usercard", ignoreCase = true) -> attrs.hasUsercard = true
        }
    }

    private fun findAnchorClose(
        html: String,
        from: Int,
    ): Int {
        var p = from
        var result = -1
        var failed = false
        while (p < html.length && result < 0 && !failed) {
            val lt = html.indexOf('<', p)
            if (lt < 0 || lt + 1 >= html.length) {
                failed = true
            } else if (isAnchorClose(html, lt)) {
                result = lt
            } else if (isAnchorStart(html, lt)) {
                failed = true
            } else {
                val gt = html.indexOf('>', lt + 1)
                if (gt < 0) failed = true else p = gt + 1
            }
        }
        return result
    }

    private fun isAnchorClose(
        html: String,
        lt: Int,
    ): Boolean =
        lt + ANCHOR_CLOSE_LEN <= html.length &&
            html[lt + 1] == '/' &&
            html[lt + 2].equals('a', ignoreCase = true) &&
            html[lt + ANCHOR_CLOSE_TAG_OFFSET] == '>'

    private fun extractInnerText(
        html: String,
        start: Int,
        end: Int,
    ): String? {
        val firstLt = html.indexOf('<', start)
        if (firstLt < 0 || firstLt >= end) return collapseWhitespaceTrim(html, start, end)
        val sb = StringBuilder(end - start)
        var p = start
        var valid = true
        while (p < end && valid) {
            if (html[p] == '<') {
                val gt = html.indexOf('>', p + 1)
                if (gt < 0 || gt >= end) valid = false else p = gt + 1
            } else {
                sb.append(html[p++])
            }
        }
        return if (valid) collapseWhitespaceTrim(sb.toString(), 0, sb.length) else null
    }

    private fun collapseWhitespaceTrim(
        text: String,
        start: Int,
        end: Int,
    ): String {
        var s = start
        var e = end
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        return when {
            s == e -> ""
            !needsCollapse(text, s, e) -> text.substring(s, e)
            else -> buildCollapsed(text, s, e)
        }
    }

    private fun needsCollapse(
        text: String,
        start: Int,
        end: Int,
    ): Boolean {
        var prevWs = false
        for (k in start until end) {
            val ws = text[k].isWhitespace()
            if (ws && (prevWs || text[k] != ' ')) return true
            prevWs = ws
        }
        return false
    }

    private fun buildCollapsed(
        text: String,
        start: Int,
        end: Int,
    ): String {
        val sb = StringBuilder(end - start)
        var prevWs = false
        for (k in start until end) {
            val ws = text[k].isWhitespace()
            if (!ws) {
                sb.append(text[k])
            } else if (!prevWs) {
                sb.append(' ')
            }
            prevWs = ws
        }
        return sb.toString()
    }

    private fun skipSpaces(
        html: String,
        from: Int,
    ): Int {
        var p = from
        while (p < html.length && html[p].isWhitespace()) p++
        return p
    }

    private fun scanAttrNameEnd(
        html: String,
        from: Int,
    ): Int {
        var p = from
        while (p < html.length && isAttrNameChar(html[p])) p++
        return p
    }

    private fun isAttrNameChar(c: Char): Boolean = !c.isWhitespace() && c != '=' && c != '>' && c != '<'

    private fun isUnquotedValueChar(c: Char): Boolean = !c.isWhitespace() && c != '>' && c != '<'
}

private fun parseAnchorsWithJsoup(html: String): List<ParsedHtmlAnchor> =
    Jsoup
        .parseBodyFragment(html)
        .select("a")
        .map { el ->
            ParsedHtmlAnchor(
                href = el.attr("href").trim(),
                hasHref = el.hasAttr("href"),
                dataPid = el.attr("data-pid").trim(),
                hasUsercard = el.hasAttr("usercard"),
                text = el.text().trim(),
            )
        }
