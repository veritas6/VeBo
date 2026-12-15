package com.weiboreopen.app

import com.weiboreopen.core.FeedPreferences
import com.weiboreopen.core.RepositoryFeed
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.ReverseTimelineEngine
import com.weiboreopen.core.engine.TimelineEntry
import com.weiboreopen.core.engine.TimelineGap
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedNavigationStateTest {
    @Test fun singleTapIsImmediateAndOnlySecondWithinWindowRefreshes() {
        val taps = FeedRetapTracker()
        assertEquals(FeedRetap(1, false), taps.tap(1000))
        assertEquals(FeedRetap(2, true), taps.tap(1400))
        assertFalse(taps.tap(1500).refresh)
        assertFalse(taps.tap(1901).refresh)
        taps.reset()
        assertFalse(taps.tap(1950).refresh)
    }

    @Test fun smallMotionDoesNotFlickerAndEitherEdgeRestoresDock() {
        val dock = DockScrollHysteresis(28f)
        assertTrue(dock.scroll(-12f, false))
        assertTrue(dock.scroll(3f, false))
        assertTrue(dock.scroll(-15f, false))
        assertFalse(dock.scroll(-14f, false))
        assertFalse(dock.scroll(10f, false))
        assertTrue(dock.scroll(0f, true))
        assertFalse(dock.scroll(-30f, false))
        assertTrue(dock.scroll(28f, false))
    }

    @Test
    fun reverseIndexesStartAtOldestAndKeepGapBetweenItsPosts() {
        val json =
            Json.parseToJsonElement(
                """{"ok":1,"data":{"statuses":[{"id":3,"user":{"id":1}},{"id":1,"user":{"id":1}}]}}""",
            )
        val posts = WeiboPayloads("http://127.0.0.1:18765").feed(json).posts
        val engine = ReverseTimelineEngine("home")
        val gap = TimelineGap("gap", "home", "3", "1")
        val forward = engine.buildDisplayList(posts, listOf(gap), FeedSortOrder.NewestFirst)
        val reverse = engine.buildDisplayList(posts, listOf(gap), FeedSortOrder.OldestFirst)
        for ((entries, order) in listOf(forward to FeedSortOrder.NewestFirst, reverse to FeedSortOrder.OldestFirst)) {
            val expected = if (order == FeedSortOrder.OldestFirst) listOf("1", "3") else listOf("3", "1")
            assertEquals(expected, entries.filterIsInstance<TimelineEntry.Post>().map { it.status.id })
            assertEquals(TimelineEntry.Gap(gap), entries[1])
            val prefix = if (order == FeedSortOrder.OldestFirst) 1 else 0
            assertEquals(prefix, visibleAnchorIndex(entries, expected.first(), order))
            assertEquals(prefix + 2, visibleAnchorIndex(entries, expected.last(), order))
            assertEquals(null, visibleAnchorIndex(entries, "absent", order))
        }
    }

    @Test
    fun retapScrollsTowardPhysicalTopAndNewestPostInBothSortOrders() {
        assertEquals(null, retapTopIndex(FeedSortOrder.NewestFirst, 0))
        assertEquals(null, retapTopIndex(FeedSortOrder.OldestFirst, 0))
        assertEquals(0, retapTopIndex(FeedSortOrder.NewestFirst, 10))
        assertEquals(9, retapTopIndex(FeedSortOrder.OldestFirst, 10))

        val json =
            Json.parseToJsonElement(
                """{"ok":1,"data":{"statuses":[{"id":9,"user":{"id":1}},{"id":4,"user":{"id":1}}]}}""",
            )
        val posts = WeiboPayloads("http://127.0.0.1:18765").feed(json).posts
        val engine = ReverseTimelineEngine("home")
        val forwardFeed =
            RepositoryFeed(
                engine.buildDisplayList(posts, emptyList(), FeedSortOrder.NewestFirst),
                FeedPreferences(FeedSortOrder.NewestFirst),
                null,
                null,
                null,
                0,
                0,
            )
        val reverseFeed =
            RepositoryFeed(
                engine.buildDisplayList(posts, emptyList(), FeedSortOrder.OldestFirst),
                FeedPreferences(FeedSortOrder.OldestFirst),
                null,
                null,
                null,
                0,
                0,
            )
        assertEquals("9", newestStatusId(forwardFeed))
        assertEquals("9", newestStatusId(reverseFeed))
    }
}
