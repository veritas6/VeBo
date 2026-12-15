package com.weiboreopen.core.engine

import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.TimelineContentFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtendedContentFilterTest {
    @Test
    fun `source and blocked author match reposts`() {
        val original = status("1").copy(sourceLabel = "Demo Android")
        val repost = status("2", repost = original)
        val rules =
            listOf(
                MuteRule("source", MuteRuleType.SOURCE, "android"),
                MuteRule("user", MuteRuleType.BLOCKED_USER, "sample-author"),
            )
        rules.forEach { rule ->
            assertEquals(
                rule.id,
                (ContentFilterEngine.evaluate(repost, listOf(rule)) as FilterDecision.Filtered).matchedRuleId,
            )
        }
    }

    @Test
    fun `content filters match direct and quoted media`() {
        val text = status("1")
        val image = status("2").copy(media = listOf(PostMedia.Picture("/image.png", null, null)))
        val video = status("3").copy(media = listOf(PostMedia.Video(null, emptyList())))
        val quoteImage = status("4", repost = image)
        val quoteVideo = status("5", repost = video)
        val posts = listOf(text, image, video, quoteImage, quoteVideo)
        val expected =
            mapOf(
                TimelineContentFilter.All to posts,
                TimelineContentFilter.OriginalOnly to posts.take(3),
                TimelineContentFilter.ImagesOnly to listOf(image, quoteImage),
                TimelineContentFilter.VideosOnly to listOf(video, quoteVideo),
            )
        expected.forEach { (filter, visible) ->
            assertEquals(
                visible,
                ContentFilterEngine.filterFeed(posts, emptyList(), contentFilter = filter).visiblePosts,
            )
        }
    }

    @Test
    fun `recent likes and tips are opt in and check the repost chain`() {
        listOf("好友赞过", "用户打赏", "最近赞过").forEach { title ->
            val original = status("1")
            val ad = original.copy(details = original.details.copy(ads = original.details.ads.copy(title = title)))
            val quote = status("2", repost = ad)
            assertEquals(FilterDecision.Keep, ContentFilterEngine.evaluate(quote, emptyList()))
            assertTrue(
                ContentFilterEngine.evaluate(quote, emptyList(), hideRecentLikes = true) is FilterDecision.Filtered,
            )
        }
    }
}
