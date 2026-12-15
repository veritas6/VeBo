package com.weiboreopen.core

import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleType
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromJsonElement

internal fun MuteRuleEntity.toRule(): MuteRule? =
    MuteRuleType.entries.firstOrNull { it.name == type }?.let { MuteRule(id, it, pattern, enabled, createdAtMs) }

internal fun MuteRule.toEntity(): MuteRuleEntity = MuteRuleEntity(id, type.name, pattern, enabled, createdAtMs)

internal fun DraftEntity.toDraft(): DraftPost? =
    DraftMode.entries.firstOrNull { it.name == mode }?.let {
        val raw = optionsJson?.let(::parseDraftOptions)
        val decoded = raw?.let(::decodeDraftOptions)
        val damaged = optionsJson != null && decoded == null
        val options = decoded ?: recoverDraftOptions(raw)
        DraftPost(
            id,
            it,
            targetStatusId,
            targetCommentId,
            text,
            updatedAtMs,
            options.images,
            options.repost,
            options.comment,
            if (damaged) null else options.visibility?.toPostVisibility(),
            options.videoUri,
            if (damaged) ContentDeclaration.Unrecognized else raw.toContentDeclaration(options.aiGenerated),
            options.videoDisplayName,
            options.repostTargetSummary,
            raw?.get("contentWarning").isTrue(),
        )
    }

private fun parseDraftOptions(json: String): JsonObject? =
    try {
        WeiboJson.parseToJsonElement(json) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

private fun decodeDraftOptions(json: JsonObject): DraftOptions? =
    try {
        WeiboJson.decodeFromJsonElement<DraftOptions>(json)
    } catch (_: SerializationException) {
        null
    }

private fun recoverDraftOptions(json: JsonObject?): DraftOptions =
    DraftOptions(
        images = (json?.get("images") as? JsonArray).orEmpty().mapNotNull { it.stringValue() },
        repost = json?.get("repost").isTrue(),
        comment = json?.get("comment").isTrue(),
        videoUri = json?.get("videoUri").stringValue(),
        videoDisplayName = json?.get("videoDisplayName").stringValue(),
        repostTargetSummary = json?.get("repostTargetSummary").stringValue(),
    )

private fun JsonElement?.stringValue(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun DraftPost.toEntity(): DraftEntity {
    val options =
        DraftOptions(
            images = imageUris,
            repost = alsoRepost,
            comment = alsoComment,
            visibility = visibility?.let { JsonPrimitive(it.name) },
            videoUri = videoUri,
            videoDisplayName = videoDisplayName,
            repostTargetSummary = repostTargetSummary,
            declaration = JsonPrimitive(declaration.name),
            contentWarning = JsonPrimitive(contentWarning),
        )
    return DraftEntity(
        id,
        mode.name,
        targetStatusId,
        targetCommentId,
        text,
        updatedAtMs,
        WeiboJson.encodeToString(options),
    )
}

@Serializable
private data class DraftOptions(
    val images: List<String> = emptyList(),
    val repost: Boolean = false,
    val comment: Boolean = false,
    val visibility: JsonElement? = JsonPrimitive(PostVisibility.Public.name),
    val videoUri: String? = null,
    val aiGenerated: Boolean = false,
    val videoDisplayName: String? = null,
    val repostTargetSummary: String? = null,
    val declaration: JsonElement = JsonPrimitive(ContentDeclaration.Unselected.name),
    val contentWarning: JsonElement = JsonPrimitive(false),
)

private fun JsonElement.toPostVisibility(): PostVisibility? {
    val name = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    return PostVisibility.entries.firstOrNull { it.name == name }
}

private fun JsonObject?.toContentDeclaration(legacyAi: Boolean): ContentDeclaration {
    val warning = this?.get("contentWarning")
    val value = this?.get("declaration")
    val selected =
        if (value == null) {
            if (legacyAi) ContentDeclaration.AiGenerated else ContentDeclaration.Unselected
        } else {
            val name = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            ContentDeclaration.entries.firstOrNull { it.name == name } ?: ContentDeclaration.Unrecognized
        }
    return if (warning != null && (warning as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == null) {
        ContentDeclaration.Unrecognized
    } else {
        selected
    }
}

private fun JsonElement?.isTrue(): Boolean = (this as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true
