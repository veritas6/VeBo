package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

private val profileDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
private val profileZone = ZoneId.of("Asia/Shanghai")

internal fun parseGender(raw: String?): UserGender =
    when (raw?.trim()?.lowercase()) {
        "m", "male", "男" -> UserGender.Male
        "f", "female", "女" -> UserGender.Female
        else -> UserGender.Unknown
    }

internal fun normalizeIpLocation(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val cleaned =
        trimmed
            .removePrefix("IP属地：")
            .removePrefix("IP属地:")
            .removePrefix("ip属地：")
            .removePrefix("ip属地:")
            .trim()
    return cleaned.takeIf(String::isNotEmpty)
}

internal fun formatProfileCreatedAt(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val dateToken = trimmed.substringBefore(' ').substringBefore('T')
    val isoDate =
        try {
            LocalDate.parse(dateToken).format(profileDateFormatter)
        } catch (_: DateTimeParseException) {
            null
        }
    return isoDate
        ?: parseCreatedAt(trimmed)?.atZone(profileZone)?.toLocalDate()?.format(profileDateFormatter)
        ?: trimmed
}

internal fun parseProfileDetail(
    payload: JsonElement,
    fallbackUid: String,
): UserProfileDetail? {
    val envelope = payload.fields
    val data = payload.content.fields
    val validEnvelope = envelope["ok"] == null || envelope.flag("ok") == true
    val hasPayload = data.isNotEmpty() || envelope["data"] is JsonObject
    val nestedUser = data["user"].fields
    val uid =
        data.text("uid")
            ?: nestedUser.text("idstr")
            ?: nestedUser.text("id")
            ?: fallbackUid.takeIf(String::isNotBlank)
    return if (!validEnvelope || !hasPayload || uid == null) {
        null
    } else {
        UserProfileDetail(
            uid = uid,
            gender = parseGender(data.text("gender") ?: nestedUser.text("gender")),
            birthday = data.text("birthday"),
            createdAt = formatProfileCreatedAt(data.text("created_at")),
            ipLocation = normalizeIpLocation(data.text("ip_location")),
            location = data.text("location") ?: nestedUser.text("location"),
            description = data.text("description") ?: nestedUser.text("description"),
            verifiedReason = data.text("verified_reason") ?: data.text("desc_text"),
            education = extractDetailLabel(data["education"], "school", "name", "text"),
            career = extractDetailLabel(data["career"], "company", "name", "title", "text"),
            website = profileWebsiteUrl(data.text("url") ?: data.text("domain_url")),
        )
    }
}

private fun extractDetailLabel(
    element: JsonElement?,
    vararg keys: String,
): String? =
    when (element) {
        null -> null
        is JsonPrimitive -> element.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
        is JsonObject -> keys.firstNotNullOfOrNull { element.text(it) }
        is JsonArray ->
            element
                .mapNotNull { item -> extractDetailLabel(item, *keys) }
                .distinct()
                .joinToString(" · ")
                .takeIf(String::isNotEmpty)
    }

private fun profileWebsiteUrl(raw: String?): String? =
    raw
        ?.let { if (it.startsWith("//")) "https:$it" else it }
        ?.toHttpUrlOrNull()
        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
        ?.newBuilder()
        ?.scheme("https")
        ?.build()
        ?.toString()

fun WeiboPayloads.userProfileDetail(
    payload: JsonElement,
    fallbackUid: String = "",
): UserProfileDetail? = parseProfileDetail(payload, fallbackUid)
