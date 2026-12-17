package com.weiboreopen.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal object UserSearchHtml {
    const val CARDS = "div.card-user, div.card-user-b"
    private val profile = Regex("""(?:(?:https?:)?//weibo\.com)?/(?:u/)?(\d+)(?:[/?#].*)?""")
    private val uid = Regex("""(?:^|[?&])uid=(\d+)(?:&|$)""")
    private val digits = Regex("""\d+""")

    fun parse(html: String): JsonObject? = parse(Jsoup.parse(html), 1)

    fun parse(
        document: Document,
        page: Int,
    ): JsonObject? {
        val users = document.select(CARDS).mapNotNull(::parseCard).distinctBy { it["id"] }
        if (users.isEmpty() && document.selectFirst(".card-no-result") == null) return null
        return buildJsonObject {
            put("ok", 1)
            put("users", buildJsonArray { users.forEach { add(it) } })
            if (users.isNotEmpty() && document.selectFirst("a.next[href]") != null) put("next_page", page + 1)
        }
    }

    private fun profileId(link: Element?): String? =
        profile.matchEntire(link?.attr("href").orEmpty())?.groupValues?.get(1)

    private fun cardId(card: Element): String? =
        card.attr("data-uid").takeIf(digits::matches)
            ?: card.select("[usercard]").firstNotNullOfOrNull {
                it
                    .attr("usercard")
                    .removePrefix("id=")
                    .substringBefore('&')
                    .takeIf(digits::matches)
            }
            ?: card.select("[action-data]").firstNotNullOfOrNull {
                uid.find(it.attr("action-data"))?.groupValues?.get(1)
            }
            ?: card.select("a:has(img)").firstNotNullOfOrNull(::profileId)

    private fun parseCard(card: Element): JsonObject? {
        val link = card.selectFirst("a.name, a.s-nobr")
        val nickname = link?.text().orEmpty()
        val id = profileId(link) ?: cardId(card)
        if (nickname.isBlank() || id == null) return null
        return buildJsonObject {
            put("id", id)
            put("screen_name", nickname)
            card.followerCount()?.let { put("followers_count", it) }
            card.selectFirst("img[src]")?.let { put("profile_image_url", it.attr("src")) }
            when {
                card.selectFirst("[action-type=unfollow], :matchesOwn(^(已关注|互相关注)$)") != null -> put("following", true)
                card.selectFirst("[action-type=follow], :matchesOwn(^[+]?\\s*关注$)") != null -> put("following", false)
            }
        }
    }
}
