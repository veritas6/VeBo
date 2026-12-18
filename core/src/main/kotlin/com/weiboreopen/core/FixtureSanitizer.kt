package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

class FixtureSanitizer(
    private val publicShortcodes: Set<String>,
) {
    private val ids = linkedMapOf<String, String>()
    private val videos = linkedMapOf<String, String>()
    private val articleIds = linkedMapOf<String, String>()
    private val externalPageIds = linkedMapOf<String, String>()
    private val externalPaths = linkedMapOf<String, String>()
    private val shortIds = linkedMapOf<String, String>()

    private fun syntheticId(id: String) = articleIds.getOrPut(id) { "230940${ID_BASE + articleIds.size}" }

    private fun syntheticPageId(raw: String): String {
        val stripped = raw.substringAfterLast(':')
        return when {
            stripped.startsWith("230940") -> syntheticId(stripped)
            stripped.startsWith("230444") ->
                externalPageIds.getOrPut(stripped) { "230444${ID_BASE + externalPageIds.size}" }
            else -> externalPageIds.getOrPut(stripped) { "231585${ID_BASE + externalPageIds.size}" }
        }
    }

    private fun syntheticExternalUrl(raw: String): String {
        val slug = externalPaths.getOrPut(raw) { "item-${ID_BASE + externalPaths.size}" }
        return "//example.invalid/article/$slug"
    }

    private fun syntheticShort(url: String): String {
        val code = url.tcnShortCode() ?: url
        val scheme = if (url.startsWith("http://", ignoreCase = true)) "http" else "https"
        val id = shortIds.getOrPut(code) { "Fixture${shortIds.size}" }
        return "$scheme://t.cn/$id"
    }

    fun sanitize(
        value: JsonElement,
        route: String,
    ): JsonElement =
        when (route) {
            "emoji" -> JsonObject(mapOf("ok" to JsonPrimitive(1), "data" to emojiConfig()))
            else -> clean(value, route)
        }.also { checkSafe(it) }

    private fun clean(
        value: JsonElement,
        key: String,
    ): JsonElement {
        if (key in groupApiPathKeys) {
            return safeGroupApiPath((value as? JsonPrimitive)?.contentOrNull)?.let(::JsonPrimitive) ?: JsonNull
        }
        return when (value) {
            is JsonArray -> JsonArray(value.map { clean(it, key) })
            is JsonObject -> cleanObject(value, key)
            is JsonPrimitive -> cleanValue(value, key)
        }
    }

    private fun cleanObject(
        value: JsonObject,
        key: String,
    ): JsonObject =
        when (key) {
            "pic_infos" ->
                JsonObject(
                    value.values
                        .mapIndexed {
                            index,
                            item,
                            ->
                            "picture-$index" to clean(item, "picture")
                        }.toMap(),
                )
            else -> JsonObject(value.filterKeys { it in fields }.mapValues { (name, item) -> clean(item, name) })
        }

    private fun cleanValue(
        value: JsonPrimitive,
        key: String,
    ): JsonElement {
        val source = value.contentOrNull ?: return JsonNull
        val target = if (key in articleLinks) articleId(source) else null
        return when {
            target != null -> JsonPrimitive("//weibo.com/article/m/show/id/${syntheticId(target)}")
            key in shortFields && short.matches(source) -> JsonPrimitive(syntheticShort(source))
            key in articleLinks && source.startsWith("sinaweibo://", ignoreCase = true) ->
                JsonPrimitive("sinaweibo://article/fixture/${syntheticPageId(source)}")
            key in articleLinks && validWebUrl(source) != null ->
                JsonPrimitive(syntheticExternalUrl(source))
            key in setOf("page_id", "object_id") -> JsonPrimitive(syntheticPageId(source))
            key in setOf("content1", "page_title", "url_title") -> JsonPrimitive("离线文章标题")
            key in setOf("content2", "page_desc") -> JsonPrimitive("离线文章摘要")
            else -> cleanMediaValue(key, source)
        }
    }

    private fun cleanMediaValue(
        key: String,
        source: String,
    ): JsonElement =
        when (key) {
            in identity -> JsonPrimitive(if (source == "0") "0" else ids.getOrPut(source) { "${ID_BASE + ids.size}" })
            in imageUrls -> JsonPrimitive("/media/cover.jpg")
            in avatarUrls -> JsonPrimitive("/media/avatar.jpg")
            in videoUrls -> JsonPrimitive(videoAsset(source))
            "url", "livephoto" ->
                JsonPrimitive(
                    if (videoExtension.containsMatchIn(source)) videoAsset(source) else "/media/cover.jpg",
                )
            else -> cleanNonMediaValue(key, source)
        }

    private fun cleanNonMediaValue(
        key: String,
        source: String,
    ): JsonElement =
        when (key) {
            "screen_name", "name" -> JsonPrimitive("离线样本用户")
            "verified" -> cleanVerified(source)
            "verified_type" -> source.toIntOrNull()?.let(::JsonPrimitive) ?: JsonNull
            "created_at" -> JsonPrimitive("Mon Nov 23 09:20:00 +0800 2026")
            "title" -> JsonPrimitive(if (source in safeTitles) source else "离线分组")
            in contentFields -> JsonPrimitive(if (source in safeTitles) source else redactContent(source))
            "type", "object_type" -> cleanType(source)
            "quality", "quality_label", "label" -> JsonPrimitive("样本画质")
            "promotion" -> JsonPrimitive(source !in setOf("0", "false", ""))
            else -> safeScalar(source)
        }

    private fun cleanVerified(source: String): JsonElement =
        when (source) {
            "true", "1" -> JsonPrimitive(true)
            "false", "0" -> JsonPrimitive(false)
            else -> JsonNull
        }

    private fun cleanType(source: String): JsonElement =
        JsonPrimitive(source.takeIf { it in mediaTypes } ?: source.toIntOrNull()?.toString().orEmpty())

    private fun safeScalar(source: String): JsonElement =
        source.toBooleanStrictOrNull()?.let(::JsonPrimitive)
            ?: source.toLongOrNull()?.let(::JsonPrimitive)
            ?: source.toDoubleOrNull()?.takeIf(Double::isFinite)?.let(::JsonPrimitive)
            ?: JsonNull

    private fun redactContent(source: String): String =
        paragraphs.split(source).joinToString("<br>") { paragraph ->
            val codes =
                shortcode
                    .findAll(paragraph)
                    .map { it.value }
                    .filter { it in publicShortcodes }
                    .toList()
            val links = short.findAll(paragraph).map { syntheticShort(it.value) }.toList()
            (listOf("已脱敏的样本文本") + codes + links).joinToString(" ")
        }

    private fun emojiConfig(): JsonObject {
        val entries =
            JsonArray(
                publicShortcodes.sorted().filter(shortcode::matches).map { code ->
                    JsonObject(mapOf("phrase" to JsonPrimitive(code), "url" to JsonPrimitive("/media/emoji.jpg")))
                },
            )
        return JsonObject(mapOf("emoticon" to entries))
    }

    private fun videoAsset(source: String): String =
        videos.getOrPut(source.substringBefore('?')) {
            if (videos.size % 2 == 0) "/media/a.mp4" else "/media/b.mp4"
        }

    private fun checkSafe(value: JsonElement) {
        when (value) {
            is JsonArray -> value.forEach(::checkSafe)
            is JsonObject ->
                value.forEach { (key, item) ->
                    check(key in fields || pictureId.matches(key))
                    checkSafe(item)
                }
            is JsonPrimitive -> {
                val content = value.contentOrNull.orEmpty()
                val checked =
                    short.replace(content) { match ->
                        val code = match.value.tcnShortCode()
                        if (code != null && code in shortIds.values) "" else match.value
                    }
                check(!prohibited.containsMatchIn(checked))
            }
        }
    }

    private companion object {
        const val ID_BASE = 1000
        val identity =
            setOf(
                "id",
                "idstr",
                "mid",
                "mblogid",
                "list_id",
                "gid",
                "max_id",
                "next_cursor",
                "since_id",
                "containerid",
                "container_id",
            )
        val groupApiPathKeys = setOf("apipath", "api_path")
        val imageUrls = setOf("page_pic", "pic_bg_new", "poster", "icon")
        val avatarUrls = setOf("profile_image_url", "avatar_hd", "avatar_large")
        val videoUrls =
            namedPlaybackHeights.keys + setOf("video_url", "video")
        val contentFields = setOf("text", "text_raw", "longTextContent")
        val safeTitles = setOf("广告", "商业推广", "赞助", "推广", "置顶")
        val short = Regex("""https?://t\.cn/[A-Za-z0-9_-]+""")
        val shortFields = setOf("short_url", "page_url", "url")
        val articleLinks = setOf("page_url", "url", "ori_url", "long_url", "h5_target_url")
        val articleFields =
            setOf(
                "object_type",
                "content1",
                "content2",
                "page_desc",
                "page_title",
                "url_title",
                "url_type",
                "page_id",
                "object_id",
                "url_struct",
                "urlStruct",
                "short_url",
                "deleted",
            )
        val mediaTypes =
            setOf(
                "pic",
                "image",
                "video",
                "livephoto",
                "live_photo",
                "dynamic",
                "article",
                "ttarticle",
                "fangle",
                "wb_collection",
                "wenda",
                "webpage",
            )
        val fields =
            articleFields + articleLinks + identity + imageUrls + avatarUrls + videoUrls +
                contentFields + groupApiPathKeys +
                setOf(
                    "ok",
                    "data",
                    "statuses",
                    "groups",
                    "group",
                    "list",
                    "mblog",
                    "status",
                    "name",
                    "screen_name",
                    "created_at",
                    "verified",
                    "verified_type",
                    "user",
                    "title",
                    "url",
                    "promotion",
                    "mblogtype",
                    "isTop",
                    "is_top",
                    "ad_state",
                    "is_paid",
                    "ad_marked",
                    "isLongText",
                    "favorited",
                    "is_favorited",
                    "liked",
                    "attitudes_status",
                    "like_status",
                    "mix_media_info",
                    "items",
                    "type",
                    "page_info",
                    "media_info",
                    "playback_list",
                    "play_info",
                    "quality",
                    "quality_label",
                    "label",
                    "pic_infos",
                    "largest",
                    "large",
                    "mw2000",
                    "original",
                    "bmiddle",
                    "thumbnail",
                    "livephoto",
                    "focus_point",
                    "x",
                    "y",
                    "left",
                    "top",
                    "width",
                    "height",
                    "retweeted_status",
                    "comments",
                    "comments_count",
                    "total_number",
                    "phrase",
                    "emoticon",
                )
        val shortcode = Regex("\\[[\\p{L}\\p{N}_-]{1,20}\\]")
        val paragraphs = Regex("(?i)<br\\s*/?>|\\n")
        val videoExtension = Regex("(?i)\\.(mp4|m3u8)([?#]|$)")
        val pictureId = Regex("picture-[0-9]+")
        val prohibited = Regex("(?i)(https?://|[?&][a-z_]+=|\\b(?:sub|wbpsess|xsrf-token|authorization)\\s*[=:])")
    }
}
