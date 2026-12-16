package com.weiboreopen.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object UserSearchHtml {
    private val card = Regex("""<div\b[^>]*\bclass=["'][^"']*\bcard-user(?:-b)?(?=[\s"'])[^>]*>""")
    private val name = Regex("""<a\b[^>]*\bclass=["'](?:name|s-nobr)(?:\s[^"']*)?["'][^>]*>([\s\S]*?)</a>""")
    private val profile = Regex("""href=["'](?:(?:https?:)?//weibo\.com)?/(?:u/)?(\d+)(?=[/?#'"])""")
    private val identifier = Regex("""(?:usercard=["']id=|[?&"']uid=|data-uid=["'])(\d+)""")
    private val image = Regex("""<img\b[^>]*\bsrc=["']([^"']+)["']""")
    private val followed = Regex("""已关注|互相关注|action-type=["']unfollow["']""")
    private val follow = Regex("""action-type=["']follow["']|>\s*\+?\s*关注\s*<""")
    private val empty = Regex("""card-no-result|未找到相关用户|没有找到相关用户""")

    fun parse(html: String): JsonObject? {
        val users =
            card
                .split(html)
                .drop(1)
                .mapNotNull(::parseCard)
                .distinctBy { it["id"] }
        if (users.isEmpty() && !empty.containsMatchIn(html)) return null
        return buildJsonObject {
            put("ok", 1)
            put("users", buildJsonArray { users.forEach { add(it) } })
        }
    }

    private fun parseCard(block: String): JsonObject? {
        val link = name.find(block)
        val nickname = SearchHtmlParser.cleanHtml(link?.groupValues?.get(1).orEmpty())
        val match = profile.find(link?.value.orEmpty()) ?: identifier.find(block) ?: profile.find(block)
        val id = match?.groupValues?.get(1)
        if (nickname.isBlank() || id == null) return null
        return buildJsonObject {
            put("id", id)
            put("screen_name", nickname)
            image.find(block)?.let { put("profile_image_url", it.groupValues[1]) }
            when {
                followed.containsMatchIn(block) -> put("following", true)
                follow.containsMatchIn(block) -> put("following", false)
            }
        }
    }
}
