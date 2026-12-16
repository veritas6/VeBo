package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

internal object SearchHtmlParser {
    private val cardSplit = Regex("""<div\s+class="card-wrap"[^>]*>""")
    private val midPattern = Regex("""\bmid="(\d+)"""")
    private val nickAttr = Regex("""\bnick-name="([^"]+)"""")
    private val nameLink = Regex("""<a[^>]*class="name"[^>]*href="([^"]*)"[^>]*>([^<]+)</a>""")
    private val uidInHref = Regex("""weibo\.com/(?:u/)?(\d+)""")
    private val avatarImg = Regex("""<div\s+class="avator"[^>]*>[\s\S]*?<img[^>]*src="([^"]+)"""")
    private val fullTextPattern = Regex("""<p[^>]*node-type="feed_list_content_full"[^>]*>([\s\S]*?)</p>""")
    private val shortTextPattern = Regex("""<p[^>]*node-type="feed_list_content"[^>]*>([\s\S]*?)</p>""")
    private val foldLinks = Regex("""<a[^>]*action-type="fl_(?:un)?fold"[^>]*>[\s\S]*?</a>""")
    private val mediaBlock = Regex("""<div\s+class="media\s+media-piclist"[^>]*>([\s\S]*?)</div>""")
    private val imgSrc = Regex("""<img[^>]*src="([^"]+)"""")
    private val fromBlock = Regex("""<div\s+class="from"[^>]*>([\s\S]*?)</div>""")
    private val anchorText = Regex("""<a[^>]*>([^<]+)</a>""")
    private val actBlock = Regex("""<div\s+class="card-act"[^>]*>([\s\S]*?)</div>""")
    private val countDigits = Regex("""(\d+)""")
    private val verifiedBlue = Regex("""icon-vip-b|approve_co""")
    private val verifiedYellow = Regex("""icon-vip-[yg]|icon-vip\b|approve\b""")
    private val htmlBreak = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val htmlTag = Regex("""<[^>]+>""")
    private val chineseDateTime = Regex("""(\d{1,2})月(\d{1,2})日\s+(\d{1,2}):(\d{2})""")
    private val todayTime = Regex("""今天\s*(\d{1,2}):(\d{2})""")
    private val minutesAgo = Regex("""(\d+)\s*分钟前""")
    private val secondsAgo = Regex("""(\d+)\s*秒前""")
    private val picSizeSegment = Regex("""/(?:thumb\d+|orj\d+|square)/""")

    fun toSearchPayload(
        html: String,
        page: Int,
        now: Instant = Instant.now(),
    ): JsonObject {
        val headers = cardSplit.findAll(html).map { it.value }.toList()
        val statuses =
            cardSplit
                .split(html)
                .drop(1)
                .mapIndexedNotNull { index, segment ->
                    parseCard(headers.getOrNull(index).orEmpty() + segment, now)
                }
        val fields =
            buildMap<String, JsonElement> {
                put("ok", JsonPrimitive(1))
                put("statuses", JsonArray(statuses))
                if (html.contains("""class="next"""") && statuses.isNotEmpty()) {
                    put("next_page", JsonPrimitive(page + 1))
                }
            }
        return JsonObject(fields)
    }

    private fun parseCard(
        block: String,
        now: Instant,
    ): JsonObject? {
        val mid =
            midPattern
                .find(block)
                ?.takeIf { block.contains("""action-type="feed_list_item"""") }
                ?.groupValues
                ?.get(1)
        val rawBody =
            fullTextPattern.find(block)?.groupValues?.get(1)
                ?: shortTextPattern.find(block)?.groupValues?.get(1)
        val text = rawBody?.let(::cleanHtml).orEmpty()
        return if (mid == null || text.isEmpty()) {
            null
        } else {
            buildStatusObject(block, mid, text, now)
        }
    }

    private fun buildStatusObject(
        block: String,
        mid: String,
        text: String,
        now: Instant,
    ): JsonObject {
        val user = parseAuthor(block, mid)
        val (createdAt, source) = parseFromMeta(block, now)
        val (reposts, comments, likes) = parseCounts(block)
        val (picIds, picInfos) = parsePictures(block)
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
        block: String,
        fallbackId: String,
    ): JsonObject {
        val linkMatch = nameLink.find(block)
        val href = linkMatch?.groupValues?.get(1).orEmpty()
        val uid = uidInHref.find(href)?.groupValues?.get(1) ?: uidInHref.find(block)?.groupValues?.get(1) ?: fallbackId
        val name =
            cleanHtml(nickAttr.find(block)?.groupValues?.get(1) ?: linkMatch?.groupValues?.get(2).orEmpty())
                .ifBlank { "微博用户" }
        val avatar =
            avatarImg
                .find(block)
                ?.groupValues
                ?.get(1)
                ?.let(::normalizeWeiboMediaUrl)
        val isBlue = verifiedBlue.containsMatchIn(block)
        val isYellow = !isBlue && verifiedYellow.containsMatchIn(block)
        return JsonObject(
            buildMap {
                put("idstr", JsonPrimitive(uid))
                put("screen_name", JsonPrimitive(name))
                avatar?.let { put("avatar_hd", JsonPrimitive(it)) }
                if (isBlue || isYellow) {
                    put("verified", JsonPrimitive(true))
                    put("verified_type", JsonPrimitive(if (isBlue) 2 else 0))
                }
            },
        )
    }

    private fun parseFromMeta(
        block: String,
        now: Instant,
    ): Pair<String?, String?> {
        val section = fromBlock.find(block)?.groupValues?.get(1) ?: return null to null
        val links =
            anchorText
                .findAll(section)
                .map { cleanHtml(it.groupValues[1]) }
                .filter(String::isNotBlank)
                .toList()
        val createdAt = links.firstOrNull()?.let { parseRelativeTime(it, now) }
        val source = links.getOrNull(1)
        return createdAt to source
    }

    private fun parseCounts(block: String): Triple<Int, Int, Int> {
        val section = actBlock.find(block)?.groupValues?.get(1) ?: return Triple(0, 0, 0)
        val items = section.split("<li").drop(1)
        val repost = items.firstOrNull { it.contains("转发") || it.contains("forward") }?.let(::extractCount) ?: 0
        val comment = items.firstOrNull { it.contains("评论") || it.contains("comment") }?.let(::extractCount) ?: 0
        val like = items.firstOrNull { it.contains("like") || it.contains("赞") }?.let(::extractCount) ?: 0
        return Triple(repost, comment, like)
    }

    private fun parsePictures(block: String): Pair<List<String>, Map<String, JsonElement>> {
        val section = mediaBlock.find(block)?.groupValues?.get(1) ?: return emptyList<String>() to emptyMap()
        val urls =
            imgSrc
                .findAll(section)
                .map { normalizeWeiboMediaUrl(it.groupValues[1]) }
                .filter { it.startsWith("https://") && !it.contains("face.t.sinajs.cn") }
                .distinct()
                .toList()
        val ids = mutableListOf<String>()
        val infos = mutableMapOf<String, JsonElement>()
        urls.forEachIndexed { index, url ->
            val id = "search_pic_$index"
            val preview = picSizeSegment.replace(url, "/mw690/")
            val large = picSizeSegment.replace(url, "/large/")
            ids += id
            infos[id] =
                JsonObject(
                    mapOf(
                        "bmiddle" to JsonObject(mapOf("url" to JsonPrimitive(preview))),
                        "large" to JsonObject(mapOf("url" to JsonPrimitive(large))),
                    ),
                )
        }
        return ids to infos
    }

    private fun extractCount(liHtml: String): Int =
        countDigits
            .find(cleanHtml(liHtml))
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull() ?: 0

    private fun parseRelativeTime(
        label: String,
        now: Instant,
    ): String? {
        val zone = ZoneId.of("Asia/Shanghai")
        val zonedNow = now.atZone(zone)
        return minutesAgo.find(label)?.let {
            now.minusSeconds(it.groupValues[1].toLong() * SECONDS_PER_MINUTE).toString()
        } ?: secondsAgo.find(label)?.let {
            now.minusSeconds(it.groupValues[1].toLong()).toString()
        } ?: todayTime.find(label)?.let { match ->
            zonedDate(zonedNow.toLocalDate(), match.groupValues[1].toInt(), match.groupValues[2].toInt(), zone)
        } ?: chineseDateTime.find(label)?.let { match ->
            val month = match.groupValues[GROUP_MONTH].toInt().coerceIn(1, MONTHS_IN_YEAR)
            val day = match.groupValues[GROUP_DAY].toInt().coerceIn(1, MAX_DAYS_IN_MONTH)
            val date = runCatching { LocalDate.of(zonedNow.year, month, day) }.getOrNull()
            date?.let {
                zonedDate(it, match.groupValues[GROUP_HOUR].toInt(), match.groupValues[GROUP_MINUTE].toInt(), zone)
            }
        }
    }

    private fun zonedDate(
        date: LocalDate,
        hour: Int,
        minute: Int,
        zone: ZoneId,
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
                zone,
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

    private const val SECONDS_PER_MINUTE = 60L
    private const val MONTHS_IN_YEAR = 12
    private const val MAX_DAYS_IN_MONTH = 31
    private const val MAX_HOUR = 23
    private const val MAX_MINUTE = 59
    private const val GROUP_MONTH = 1
    private const val GROUP_DAY = 2
    private const val GROUP_HOUR = 3
    private const val GROUP_MINUTE = 4
}
