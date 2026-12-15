package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun JsonElement.withReadingNeighborTrial(trial: ReadingNeighborTrial?): JsonElement {
    if (trial?.id == null) return this
    val data = fields.getValue("data")
    val posts =
        data.fields.getValue("statuses").rows.map { post ->
            if (post.fields.text("id") == "8103") post.withNeighborUrl(trial) else post
        }
    return replacing("data", data.replacing("statuses", JsonArray(posts)))
}

private fun JsonElement.withNeighborUrl(trial: ReadingNeighborTrial): JsonElement {
    val pictures = fields.getValue("pic_infos")
    val picture = pictures.fields.getValue("p1")
    val largest = picture.fields.getValue("largest")
    val updated = largest.replacing("url", JsonPrimitive("/media/cover.jpg?${trial.previewQuery}"))
    return replacing("pic_infos", pictures.replacing("p1", picture.replacing("largest", updated)))
}

private fun JsonElement.replacing(
    key: String,
    value: JsonElement,
): JsonObject = JsonObject(fields + (key to value))
