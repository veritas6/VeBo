package com.weiboreopen.core.engine

import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.Author
import com.weiboreopen.core.PostDetails
import com.weiboreopen.core.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentFilterEngineTest {
    @Test
    fun `each structured ad signal is recognized including legacy type and signed state`() {
        val signals =
            listOf(
                cleanAds.copy(promotion = true),
                cleanAds.copy(type = 1),
                cleanAds.copy(type = 2),
                cleanAds.copy(state = 1),
                cleanAds.copy(state = -1),
                cleanAds.copy(paid = true),
                cleanAds.copy(marked = true),
            )
        signals.forEach { ad ->
            val decision = ContentFilterEngine.evaluate(status("1", ads = ad), emptyList()) as FilterDecision.Filtered
            assertTrue(decision.isAd)
        }
        val ordinary = status("1", ads = cleanAds.copy(state = 0))
        assertEquals(FilterDecision.Keep, ContentFilterEngine.evaluate(ordinary, emptyList()))
    }

    @Test
    fun `promotional titles and repost ads are recognized with an opt out`() {
        listOf("广告", "推广", "热门内容", "推荐", "大家正在看", "赞助").forEach { title ->
            val ad = status("1", ads = cleanAds.copy(title = "平台$title · 更多"))
            val post = status("2", repost = ad)
            assertTrue((ContentFilterEngine.evaluate(post, emptyList()) as FilterDecision.Filtered).isAd)
            assertEquals(FilterDecision.Keep, ContentFilterEngine.evaluate(post, emptyList(), filterAds = false))
        }
        assertEquals(FilterDecision.Keep, ContentFilterEngine.evaluate(status("1", text = "推荐一本书"), emptyList()))
    }

    @Test
    fun `each rule can match the original or the repost case insensitively`() {
        val post = status("1", text = "An Example #Kotlin Tips#", author = Author("DEMO-7", "DemoUser", null))
        val rules =
            listOf(
                MuteRule("keyword", MuteRuleType.KEYWORD, " example "),
                MuteRule("id", MuteRuleType.USER_ID, "demo-7"),
                MuteRule("name", MuteRuleType.USER_NAME, "demouser"),
                MuteRule("topic", MuteRuleType.TOPIC, "#kotlin tips#"),
            )
        for (rule in rules) {
            val direct = ContentFilterEngine.evaluate(post, listOf(rule)) as FilterDecision.Filtered
            val quote = status("2", repost = post)
            val repost = ContentFilterEngine.evaluate(quote, listOf(rule)) as FilterDecision.Filtered
            assertEquals(rule.id, direct.matchedRuleId)
            assertEquals(direct, repost)
        }
    }

    @Test
    fun `inactive empty and partial identity rules do not match`() {
        val post = status("1", text = "example #Kotlin Tips#", author = Author("27", "DemoUser", null))
        val rules =
            listOf(
                MuteRule("disabled", MuteRuleType.KEYWORD, "example", enabled = false),
                MuteRule("blank", MuteRuleType.KEYWORD, "  "),
                MuteRule("id", MuteRuleType.USER_ID, "7"),
                MuteRule("name", MuteRuleType.USER_NAME, "Demo"),
                MuteRule("topic", MuteRuleType.TOPIC, "Kotlin"),
            )
        assertEquals(FilterDecision.Keep, ContentFilterEngine.evaluate(post, rules))
    }

    @Test
    fun `hidden posts return on undo and feed counts each exclusion once`() {
        val ad = status("1", ads = cleanAds.copy(paid = true))
        val posts = listOf(ad, status("2", text = "blocked"), status("3"), status("4"))
        val rules = listOf(MuteRule("keyword", MuteRuleType.KEYWORD, "blocked"))
        val hidden = ContentFilterEngine.filterFeed(posts, rules, setOf("3"))
        assertEquals(FilteredFeedResult(listOf(posts[3]), adBlockedCount = 1, ruleBlockedCount = 2), hidden)
        val undone = ContentFilterEngine.filterFeed(posts, rules, emptySet())
        assertEquals(FilteredFeedResult(posts.takeLast(2), adBlockedCount = 1, ruleBlockedCount = 1), undone)
    }
}

private val cleanAds = AdSignals(false, null, null, null, false, false)

internal fun status(
    id: String,
    text: String = "普通微博",
    ads: AdSignals = cleanAds,
    author: Author = Author("sample-author", "示例用户", null),
    repost: Status? = null,
): Status = Status(id, id, author, text, null, PostDetails(false, ads, null, null), emptyList(), repost)
