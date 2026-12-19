package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException

internal object DiscoveryPayloads {
    fun hotSearch(payload: JsonElement): List<HotSearchItem> {
        val data = payload.content
        val rows = data.fields["realtime"] ?: data.fields["band_list"] ?: data.fields["list"] ?: data
        return buildList {
            for (row in rows.rows) hotItem(row.fields, size + 1)?.let(::add)
        }
    }

    private fun hotItem(
        fields: Map<String, JsonElement>,
        rank: Int,
    ): HotSearchItem? {
        val word = fields.text("word") ?: fields.text("note")
        val label = fields.text("label_name")
        val isAd = fields.flag("is_ad") == true || fields.flag("ad") == true || label == "广告"
        if (word == null || isAd) return null
        return HotSearchItem(
            rank,
            word,
            (fields.text("raw_hot") ?: fields.text("raw_num") ?: fields.text("num"))?.toLongOrNull() ?: 0,
            label,
        )
    }

    fun profile(
        payload: JsonElement,
        loopbackOrigin: String?,
    ): UserProfile? {
        val data = payload.content.fields
        val fields = data["user"].fields.ifEmpty { data }
        val id = fields.text("idstr") ?: fields.text("id") ?: fields.text("uid") ?: return null
        return UserProfile(
            id = id,
            name = profileDisplayName(fields),
            avatar = profileAvatar(fields, loopbackOrigin),
            coverUrl = mediaUrl(fields.text("cover_image_phone") ?: fields.text("cover_image"), loopbackOrigin),
            description = fields.text("description").orEmpty(),
            verifiedReason = fields.text("verified_reason"),
            followersCount =
                parseFollowerCount(fields.text("followers_count"))
                    ?: parseFollowerCount(fields.text("followers_count_str")),
            friendsCount = fields.count("friends_count"),
            statusesCount = fields.count("statuses_count"),
            following = fields.flag("following"),
            followMe = fields.flag("follow_me"),
            location = fields.text("location"),
            verified = fields.flag("verified") == true,
            verificationType = fields.text("verified_type")?.toIntOrNull(),
            gender = parseGender(fields.text("gender")),
            remark = fields.text("remark"),
            specialFollow = fields.flag("special_follow") ?: fields.flag("is_special_attention"),
            blocked = data.flag("block") ?: fields.flag("block"),
        )
    }

    private fun profileDisplayName(fields: Map<String, JsonElement>): String =
        fields.text("screen_name")
            ?: fields.text("name")
            ?: fields.text("nick")
            ?: fields.text("title_sub")
            ?: "微博用户"

    private fun profileAvatar(
        fields: Map<String, JsonElement>,
        loopbackOrigin: String?,
    ): String? =
        mediaUrl(
            fields.text("avatar_hd")
                ?: fields.text("profile_image_url")
                ?: fields.text("avatar")
                ?: fields.text("pic"),
            loopbackOrigin,
        )
}

internal fun Map<String, JsonElement>.count(vararg keys: String): Int =
    keys.firstNotNullOfOrNull { text(it)?.toIntOrNull()?.coerceAtLeast(0) } ?: 0

internal fun nextPage(fields: Map<String, JsonElement>): Int? =
    (fields.text("next_page") ?: fields.text("nextPage"))?.toIntOrNull()?.takeIf { it > 0 }

private fun Map<String, JsonElement>.nonBooleanText(key: String): String? {
    val primitive = get(key) as? JsonPrimitive ?: return null
    return primitive
        .takeIf { it.isString || it.booleanOrNull == null }
        ?.contentOrNull
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it != "0" }
}

internal fun writeId(fields: Map<String, JsonElement>): String? {
    val pictureId =
        when (val pics = fields["pics"]) {
            is JsonArray -> pics.firstOrNull().fields.nonBooleanText("pid")
            is JsonObject -> pics.values.firstNotNullOfOrNull { it.fields.nonBooleanText("pid") }
            else -> null
        }
    return fields.nonBooleanText("pid") ?: pictureId ?: fields.nonBooleanText("idstr") ?: fields.nonBooleanText("id")
}

internal fun parseCreatedAt(raw: String?): Instant? =
    raw?.let {
        try {
            if (it.contains('T') &&
                !it.contains(' ')
            ) {
                Instant.parse(it)
            } else {
                ZonedDateTime.parse(it, weiboDate).toInstant()
            }
        } catch (_: DateTimeParseException) {
            null
        }
    }

internal fun urlCard(
    fields: Map<String, JsonElement>,
    loopbackOrigin: String?,
): UrlCard? {
    val short = linkUrl(fields.text("short_url"), loopbackOrigin)
    val direct =
        listOf("long_url", "h5_target_url", "ori_url", "page_url", "url")
            .firstNotNullOfOrNull { key ->
                linkUrl(fields.text(key), loopbackOrigin)
                    ?.takeUnless { it.toHttpUrlOrNull()?.host.equals("t.cn", ignoreCase = true) }
            }
    val schemeStatus =
        listOf("ori_url", "page_url", "url", "long_url", "h5_target_url")
            .firstNotNullOfOrNull { canonicalWeiboStatusUrlFromScheme(fields.text(it)) }
    val fallback =
        listOf("long_url", "h5_target_url", "ori_url", "page_url", "url")
            .firstNotNullOfOrNull { linkUrl(fields.text(it), loopbackOrigin) }
            ?: short
    val url = direct ?: schemeStatus ?: fallback
    return url?.let {
        UrlCard(
            fields.text("url_title") ?: fields.text("page_title") ?: fields.text("title") ?: it,
            it,
            short,
            mediaUrl(fields.text("url_type_pic") ?: fields.text("page_pic"), loopbackOrigin),
            fields.text("url_type") ?: fields.text("object_type"),
            fields.text("object_id")
                ?: fields.text("page_id")
                ?: fields.text("ori_url")?.schemeQueryParam("object_id"),
        )
    }
}

private fun String.schemeQueryParam(name: String): String? {
    val query = substringAfter('?', "").substringBefore('#')
    if (query.isEmpty()) return null
    return query
        .split('&')
        .firstNotNullOfOrNull { pair ->
            val key = pair.substringBefore('=')
            val value = pair.substringAfter('=', "")
            if (key == name && value.isNotBlank()) value else null
        }
}

private fun linkUrl(
    raw: String?,
    loopbackOrigin: String?,
): String? {
    val parsed =
        httpCandidate(raw)
            ?.toHttpUrlOrNull()
            ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
            ?: return null
    val loopback = parseLoopbackOrigin(loopbackOrigin)
    val keepLoopback =
        loopback != null &&
            parsed.host.equals(loopback.host, ignoreCase = true) &&
            parsed.scheme == loopback.scheme &&
            parsed.port == loopback.port
    return if (keepLoopback || parsed.isHttps) {
        parsed.toString()
    } else {
        parsed
            .newBuilder()
            .scheme("https")
            .build()
            .toString()
    }
}

fun WeiboPayloads.search(payload: JsonElement): FeedPage {
    val data = payload.content
    val direct = feed(payload)
    val posts =
        if (direct.posts.isEmpty()) {
            searchStatuses(
                data.fields["cards"],
            ).distinctBy(Status::id).toList()
        } else {
            direct.posts
        }
    return direct.copy(posts = posts)
}

fun WeiboPayloads.favorites(payload: JsonElement): FeedPage {
    val data = payload.content
    val items = data.fields["favorites"] ?: data.fields["list"] ?: data
    val posts = items.rows.mapNotNull(::feedStatus)
    return if (posts.isEmpty()) feed(payload) else FeedPage(posts, cursor(data.fields), nextPage(data.fields))
}

private fun WeiboPayloads.searchStatuses(value: JsonElement?): Sequence<Status> =
    value.rows.asSequence().flatMap { card ->
        val fields = card.fields
        listOfNotNull(fields["mblog"]?.let(::feedStatus), fields["status"]?.let(::feedStatus)).asSequence() +
            searchStatuses(fields["card_group"]) + searchStatuses(fields["cards"])
    }

fun WeiboPayloads.hotSearch(payload: JsonElement): List<HotSearchItem> = DiscoveryPayloads.hotSearch(payload)

fun WeiboPayloads.userProfile(payload: JsonElement): UserProfile? = DiscoveryPayloads.profile(payload, loopbackOrigin)
