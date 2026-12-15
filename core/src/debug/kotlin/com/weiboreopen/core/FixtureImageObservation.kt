package com.weiboreopen.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.EventListener

internal class FixtureImageObservation(
    storageId: String,
    private val port: Int,
    private val clock: () -> Long,
    private val emit: (String) -> Unit,
) : EventListener() {
    private val query = "image_trial=$storageId"
    private var sequence = 0L

    override fun callStart(call: Call) {
        val request = call.request()
        val url = request.url
        if (url.scheme == "http" && url.host == "127.0.0.1" && url.port == port) {
            report("client_start", request.method, url.encodedPath, url.encodedQuery.orEmpty())
        }
    }

    fun received(
        method: String,
        path: String,
        query: String,
    ) = report("server_receive", method, path, query)

    private fun report(
        phase: String,
        method: String,
        path: String,
        query: String,
    ) {
        if (method != "GET" || query != this.query) return
        val asset =
            when (path) {
                AVATAR_PATH -> "avatar"
                PREVIEW_PATH -> "body-preview"
                ORIGINAL_PATH -> "body-original"
                else -> return
            }
        record(phase, asset)
    }

    @Synchronized
    private fun record(
        phase: String,
        asset: String,
    ) {
        emit("image_trial phase=$phase asset=$asset seq=${++sequence} ns=${clock()}")
    }

    fun feed(
        filler: JsonElement,
        visual: JsonElement,
    ): JsonObject {
        // The display engine sorts by numeric ID. Keep filler on both sides of the observed post.
        val data = filler.fields.getValue("data")
        val posts = data.fields.getValue("statuses").rows
        val visualPosts = visual.content.fields.getValue("statuses")
        val quality = visualPosts.rows.first { it.fields.text("id") == TARGET_ID.toString() }
        val trialPosts =
            posts.mapIndexed { index, post ->
                if (index == TARGET_INDEX) {
                    target(quality, post.fields.getValue("created_at"))
                } else {
                    val id = TARGET_ID + TARGET_INDEX - index
                    JsonObject(
                        post.fields + mapOf("id" to JsonPrimitive(id), "mblogid" to JsonPrimitive(id.toString())),
                    )
                }
            }
        return fixtureSuccess(JsonObject(mapOf("statuses" to JsonArray(trialPosts))))
    }

    private fun target(
        post: JsonElement,
        time: JsonElement,
    ): JsonObject {
        val author = post.fields.getValue("user").fields + ("profile_image_url" to url(AVATAR_PATH))
        val picturesById = post.fields.getValue("pic_infos").fields
        val pictures = picturesById.getValue("quality").fields
        val variants =
            pictures +
                mapOf(
                    "largest" to JsonObject(pictures.getValue("largest").fields + ("url" to url(ORIGINAL_PATH))),
                    "bmiddle" to JsonObject(pictures.getValue("bmiddle").fields + ("url" to url(PREVIEW_PATH))),
                )
        return JsonObject(
            post.fields +
                mapOf(
                    "created_at" to time,
                    "user" to JsonObject(author),
                    "pic_infos" to JsonObject(mapOf("quality" to JsonObject(variants))),
                ),
        )
    }

    private fun url(path: String) = JsonPrimitive("$path?$query")

    companion object {
        private const val TARGET_ID = 988
        private const val TARGET_INDEX = 8
        private const val AVATAR_PATH = "/media/avatar.jpg"
        private const val PREVIEW_PATH = "/media/quality-preview.jpg"
        private const val ORIGINAL_PATH = "/media/quality-original.jpg"
    }
}
