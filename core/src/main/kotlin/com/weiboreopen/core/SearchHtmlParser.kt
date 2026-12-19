package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

internal object SearchHtmlParser {
    private val uidInHref = Regex("""weibo\.com/(?:u/)?(\d+)""")
    private val foldLinks = Regex("""<a[^>]*action-type="fl_(?:un)?fold"[^>]*>[\s\S]*?</a>""")
    private val countToken = Regex("""(?:\d{1,3}(?:[,，]\d{3})+|\d+)(?:\.\d+)?\s*[万亿]?""")
    private val verifiedBlue = Regex("""icon-vip-b|approve_co""")
    private val verifiedYellow = Regex("""icon-vip-[yg]|icon-vip\b|approve\b""")
    private val htmlBreak = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val htmlTag = Regex("""<[^>]+>""")
    private val chineseDateTime = Regex("""(\d{1,2})月(\d{1,2})日\s+(\d{1,2}):(\d{2})""")
    private val todayTime = Regex("""今天\s*(\d{1,2}):(\d{2})""")
    private val minutesAgo = Regex("""(\d+)\s*分钟前""")
    private val secondsAgo = Regex("""(\d+)\s*秒前""")
    private val picSizeSegment = Regex("""/(?:thumb\d+|orj\d+|square)/""")
    private val shanghaiZone: ZoneId = ZoneId.of("Asia/Shanghai")

    fun parse(
        document: Document,
        page: Int,
        now: Instant = Instant.now(),
    ): JsonObject? {
        val zonedNow = now.atZone(shanghaiZone)
        val scan = DocumentScan()
        scanDocument(document.body(), scan)
        val statuses = scan.cards.mapNotNull { parseCardElement(it, now, zonedNow) }
        if (statuses.isEmpty() && !scan.hasNoResult) return null
        val fields =
            buildMap<String, JsonElement> {
                put("ok", JsonPrimitive(1))
                put("statuses", JsonArray(statuses))
                if (scan.hasNext && statuses.isNotEmpty()) put("next_page", JsonPrimitive(page + 1))
            }
        return JsonObject(fields)
    }

    private class DocumentScan {
        val cards = ArrayList<Element>()
        var hasNoResult = false
        var hasNext = false
    }

    private fun scanDocument(
        root: Element?,
        scan: DocumentScan,
    ) {
        if (root == null) return
        val stack = ArrayDeque<Element>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val el = stack.removeLast()
            if (recordDocumentNode(el, scan)) continue
            val children = el.children()
            for (i in children.lastIndex downTo 0) stack.addLast(children[i])
        }
    }

    private fun recordDocumentNode(
        el: Element,
        scan: DocumentScan,
    ): Boolean {
        val tag = el.normalName()
        val isCard = tag == "div" && isFeedCard(el)
        if (isCard) {
            scan.cards.add(el)
        } else {
            if (!scan.hasNoResult && el.hasClass("card-no-result")) scan.hasNoResult = true
            if (!scan.hasNext && isNextLink(el, tag)) scan.hasNext = true
        }
        return isCard
    }

    private fun isFeedCard(el: Element): Boolean =
        el.hasClass("card-wrap") && el.attr("action-type") == "feed_list_item" && el.hasAttr("mid")

    private fun isNextLink(
        el: Element,
        tag: String,
    ): Boolean = tag == "a" && el.hasClass("next") && el.hasAttr("href")

    private class CardData {
        var bodyFull: Element? = null
        var bodyShort: Element? = null
        var nameEl: Element? = null
        var firstNickAttr: String? = null
        var fallbackUid: String? = null
        var avatar: String? = null
        var isBlue = false
        var isYellow = false
        var fromDiv: Element? = null
        var actDiv: Element? = null
        var mediaDiv: Element? = null
    }

    private fun walkCard(
        el: Element,
        data: CardData,
        inAvator: Boolean,
    ) {
        recordCardBadgesAndNick(el, data)
        val tag = el.normalName()
        recordCardElement(el, tag, data, inAvator)
        val nextInAvator = inAvator || (tag == "div" && el.hasClass("avator"))
        for (child in el.children()) walkCard(child, data, nextInAvator)
    }

    private fun recordCardBadgesAndNick(
        el: Element,
        data: CardData,
    ) {
        val cls = el.className()
        if (cls.isNotEmpty() && !data.isBlue) {
            if (verifiedBlue.containsMatchIn(cls)) {
                data.isBlue = true
            } else if (!data.isYellow && verifiedYellow.containsMatchIn(cls)) {
                data.isYellow = true
            }
        }
        if (data.firstNickAttr == null) {
            el.attr("nick-name").takeIf(String::isNotBlank)?.let { data.firstNickAttr = it }
        }
    }

    private fun recordCardElement(
        el: Element,
        tag: String,
        data: CardData,
        inAvator: Boolean,
    ) {
        when (tag) {
            "p" -> recordBodyParagraph(el, data)
            "a" -> recordAnchor(el, data)
            "img" ->
                if (inAvator && data.avatar == null) {
                    el.attr("src").takeIf(String::isNotBlank)?.let { data.avatar = normalizeWeiboMediaUrl(it) }
                }
            "div" -> recordSectionDiv(el, data)
        }
    }

    private fun recordBodyParagraph(
        el: Element,
        data: CardData,
    ) {
        when (el.attr("node-type")) {
            "feed_list_content_full" -> if (data.bodyFull == null) data.bodyFull = el
            "feed_list_content" -> if (data.bodyShort == null) data.bodyShort = el
        }
    }

    private fun recordAnchor(
        el: Element,
        data: CardData,
    ) {
        if (data.nameEl == null && el.hasClass("name")) data.nameEl = el
        if (data.fallbackUid == null) {
            val href = el.attr("href")
            if (href.isNotEmpty()) {
                uidInHref
                    .find(href)
                    ?.groupValues
                    ?.get(1)
                    ?.let { data.fallbackUid = it }
            }
        }
    }

    private fun recordSectionDiv(
        el: Element,
        data: CardData,
    ) {
        if (data.fromDiv == null && el.hasClass("from")) data.fromDiv = el
        if (data.actDiv == null && el.hasClass("card-act")) data.actDiv = el
        if (data.mediaDiv == null && el.hasClass("media") && el.hasClass("media-piclist")) data.mediaDiv = el
    }

    private fun parseCardElement(
        card: Element,
        now: Instant,
        zonedNow: ZonedDateTime,
    ): JsonObject? {
        val mid = card.attr("mid").trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        val data = mid?.let { CardData().also { walkCard(card, it, inAvator = false) } }
        val bodyEl = data?.let { it.bodyFull ?: it.bodyShort }
        val text = bodyEl?.let(::extractBodyText).orEmpty()
        return if (mid != null && data != null && text.isNotEmpty()) {
            buildStatusObject(data, mid, text, now, zonedNow)
        } else {
            null
        }
    }

    private fun extractBodyText(bodyEl: Element): String {
        val sb = StringBuilder()
        appendCleanNodes(bodyEl, sb)
        return sb.toString().replace("\u200B", "").trim()
    }

    private fun appendCleanNodes(
        node: Node,
        out: StringBuilder,
    ) {
        when (node) {
            is TextNode -> out.append(node.wholeText)
            is Element -> {
                val tag = node.normalName()
                val isFold = tag == "a" && node.attr("action-type") in setOf("fl_fold", "fl_unfold")
                if (tag == "br") {
                    out.append('\n')
                } else if (!isFold) {
                    for (child in node.childNodes()) appendCleanNodes(child, out)
                }
            }
        }
    }

    private fun buildStatusObject(
        data: CardData,
        mid: String,
        text: String,
        now: Instant,
        zonedNow: ZonedDateTime,
    ): JsonObject {
        val user = parseAuthor(data, mid)
        val (createdAt, source) = parseFromMeta(data.fromDiv, now, zonedNow)
        val (reposts, comments, likes) = parseCounts(data.actDiv)
        val (picIds, picInfos) = parsePictures(data.mediaDiv)
        return JsonObject(
            buildMap {
                put("idstr", JsonPrimitive(mid))
                put("mblogid", JsonPrimitive(mid))
                put("text_raw", JsonPrimitive(text))
                put("user", user)
                createdAt?.let { put("created_at", JsonPrimitive(it)) }
                source?.let { put("source", JsonPrimitive(it)) }
                put("reposts_count", JsonPrimitive(reposts))
                put("comments_count", JsonPrimitive(comments))
                put("attitudes_count", JsonPrimitive(likes))
                if (picIds.isNotEmpty()) {
                    put("pic_ids", JsonArray(picIds.map(::JsonPrimitive)))
                    put("pic_infos", JsonObject(picInfos))
                }
            },
        )
    }

    private fun parseAuthor(
        data: CardData,
        fallbackId: String,
    ): JsonObject {
        val nameEl = data.nameEl
        val uid =
            uidInHref.find(nameEl?.attr("href").orEmpty())?.groupValues?.get(1)
                ?: data.fallbackUid
                ?: fallbackId
        val name = (data.firstNickAttr ?: nameEl?.text().orEmpty()).replace("\u200B", "").trim().ifBlank { "微博用户" }
        val isBlue = data.isBlue
        val isYellow = !isBlue && data.isYellow
        return JsonObject(
            buildMap {
                put("idstr", JsonPrimitive(uid))
                put("screen_name", JsonPrimitive(name))
                data.avatar?.let { put("avatar_hd", JsonPrimitive(it)) }
                if (isBlue || isYellow) {
                    put("verified", JsonPrimitive(true))
                    put("verified_type", JsonPrimitive(if (isBlue) 2 else 0))
                }
            },
        )
    }

    private fun parseFromMeta(
        section: Element?,
        now: Instant,
        zonedNow: ZonedDateTime,
    ): Pair<String?, String?> {
        if (section == null) return null to null
        val links = ArrayList<String>(2)
        collectAnchorsText(section, links)
        return links.firstOrNull()?.let { parseRelativeTime(it, now, zonedNow) } to links.getOrNull(1)
    }

    private fun collectAnchorsText(
        el: Element,
        out: MutableList<String>,
    ) {
        if (el.normalName() == "a") {
            val cleaned = el.text().replace("\u200B", "").trim()
            if (cleaned.isNotBlank()) out.add(cleaned)
        } else {
            for (child in el.children()) collectAnchorsText(child, out)
        }
    }

    private fun parseCounts(section: Element?): Triple<Int, Int, Int> {
        if (section == null) return Triple(0, 0, 0)
        val items = ArrayList<Element>(ACTION_SLOT_CAPACITY)
        collectTag(section, "li", items)
        var repost = 0
        var comment = 0
        var like = 0
        var foundRepost = false
        var foundComment = false
        var foundLike = false
        for (item in items) {
            val text = item.text()
            val signal = collectItemSignals(item, text)
            if (!foundRepost && (signal.contains("转发") || signal.contains("forward"))) {
                repost = extractCount(text)
                foundRepost = true
            }
            if (!foundComment && (signal.contains("评论") || signal.contains("comment"))) {
                comment = extractCount(text)
                foundComment = true
            }
            if (!foundLike && (signal.contains("like") || signal.contains("赞"))) {
                like = extractCount(text)
                foundLike = true
            }
        }
        return Triple(repost, comment, like)
    }

    private fun collectItemSignals(
        item: Element,
        text: String,
    ): String = StringBuilder(text).also { appendAttrSignals(item, it) }.toString()

    private fun appendAttrSignals(
        el: Element,
        out: StringBuilder,
    ) {
        for (attr in el.attributes()) out.append(' ').append(attr.value)
        for (child in el.children()) appendAttrSignals(child, out)
    }

    private fun parsePictures(section: Element?): Pair<List<String>, Map<String, JsonElement>> {
        val seen = section?.let(::collectPictureUrls).orEmpty()
        if (seen.isEmpty()) return emptyList<String>() to emptyMap()
        val ids = ArrayList<String>(seen.size)
        val infos = LinkedHashMap<String, JsonElement>(seen.size)
        seen.forEachIndexed { index, url ->
            val id = "search_pic_$index"
            ids.add(id)
            infos[id] =
                JsonObject(
                    mapOf(
                        "bmiddle" to JsonObject(mapOf("url" to JsonPrimitive(picSizeSegment.replace(url, "/mw690/")))),
                        "large" to JsonObject(mapOf("url" to JsonPrimitive(picSizeSegment.replace(url, "/large/")))),
                    ),
                )
        }
        return ids to infos
    }

    private fun collectPictureUrls(section: Element): Set<String> {
        val imgs = ArrayList<Element>()
        collectTag(section, "img", imgs)
        val seen = LinkedHashSet<String>()
        for (img in imgs) {
            val src = img.attr("src")
            if (src.isNotEmpty()) {
                val url = normalizeWeiboMediaUrl(src)
                if (url.startsWith("https://") && !url.contains("face.t.sinajs.cn")) seen.add(url)
            }
        }
        return seen
    }

    private fun collectTag(
        el: Element,
        targetTag: String,
        out: MutableList<Element>,
    ) {
        if (el.normalName() == targetTag) out.add(el)
        for (child in el.children()) collectTag(child, targetTag, out)
    }

    private fun extractCount(text: String): Int {
        val token = countToken.find(text.replace("\u200B", "").trim())?.value
        val parsed = token?.let(::parseFollowerCount) ?: 0L
        return parsed.coerceIn(0L, MAX_INT_AS_LONG).toInt()
    }

    private fun parseRelativeTime(
        label: String,
        now: Instant,
        zonedNow: ZonedDateTime,
    ): String? =
        parseAgoSeconds(label, now)
            ?: parseTodayTime(label, zonedNow)
            ?: parseChineseDateTime(label, zonedNow)

    private fun parseAgoSeconds(
        label: String,
        now: Instant,
    ): String? {
        val seconds =
            minutesAgo.find(label)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it <= MAX_RELATIVE_MINUTES }?.let {
                it * SECONDS_PER_MINUTE
            } ?: secondsAgo
                .find(label)
                ?.groupValues
                ?.get(1)
                ?.toLongOrNull()
                ?.takeIf { it <= MAX_RELATIVE_SECONDS }
        return seconds?.let { runCatching { now.minusSeconds(it).toString() }.getOrNull() }
    }

    private fun parseTodayTime(
        label: String,
        zonedNow: ZonedDateTime,
    ): String? {
        val match = todayTime.find(label) ?: return null
        val hour = match.groupValues[1].toIntOrNull()
        val minute = match.groupValues[2].toIntOrNull()
        return if (hour != null && minute != null) zonedDate(zonedNow.toLocalDate(), hour, minute) else null
    }

    private fun parseChineseDateTime(
        label: String,
        zonedNow: ZonedDateTime,
    ): String? {
        val match = chineseDateTime.find(label) ?: return null
        val month = match.groupValues[GROUP_MONTH].toIntOrNull()?.coerceIn(1, MONTHS_IN_YEAR)
        val day = match.groupValues[GROUP_DAY].toIntOrNull()?.coerceIn(1, MAX_DAYS_IN_MONTH)
        val hour = match.groupValues[GROUP_HOUR].toIntOrNull()
        val minute = match.groupValues[GROUP_MINUTE].toIntOrNull()
        val date =
            if (month != null && day != null) {
                runCatching { LocalDate.of(zonedNow.year, month, day) }.getOrNull()
            } else {
                null
            }
        return if (date != null && hour != null && minute != null) zonedDate(date, hour, minute) else null
    }

    private fun zonedDate(
        date: LocalDate,
        hour: Int,
        minute: Int,
    ): String =
        ZonedDateTime
            .of(
                date.year,
                date.monthValue,
                date.dayOfMonth,
                hour.coerceIn(0, MAX_HOUR),
                minute.coerceIn(0, MAX_MINUTE),
                0,
                0,
                shanghaiZone,
            ).toInstant()
            .toString()

    private fun normalizeWeiboMediaUrl(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://") -> "https://${trimmed.removePrefix("http://")}"
            else -> trimmed
        }
    }

    internal fun cleanHtml(raw: String): String {
        val unfolded = foldLinks.replace(raw, "")
        val withNewlines = htmlBreak.replace(unfolded, "\n")
        val stripped = htmlTag.replace(withNewlines, "")
        return stripped
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("\u200B", "")
            .trim()
    }

    private const val ACTION_SLOT_CAPACITY = 4
    private const val MAX_INT_AS_LONG = 2_147_483_647L
    private const val SECONDS_PER_MINUTE = 60L
    private const val MAX_RELATIVE_SECONDS = 3_153_600_000L
    private const val MAX_RELATIVE_MINUTES = MAX_RELATIVE_SECONDS / SECONDS_PER_MINUTE
    private const val MONTHS_IN_YEAR = 12
    private const val MAX_DAYS_IN_MONTH = 31
    private const val MAX_HOUR = 23
    private const val MAX_MINUTE = 59
    private const val GROUP_MONTH = 1
    private const val GROUP_DAY = 2
    private const val GROUP_HOUR = 3
    private const val GROUP_MINUTE = 4
}
