package com.weiboreopen.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ReverseTimelineEngineTest {
    private val engine = ReverseTimelineEngine("friends")

    @Test
    fun `refresh overlaps cached posts and keeps incoming copies`() {
        val newest = status("5000000000000010", text = "updated")
        val state =
            engine.mergeRefreshPage(
                listOf(status("5000000000000009"), status(newest.id)),
                existingGaps = emptyList(),
                incomingPage = listOf(newest, status("5000000000000011")),
                incomingNextCursor = "5000000000000008",
            )
        assertEquals(listOf("5000000000000011", newest.id, "5000000000000009"), state.posts.map { it.id })
        assertEquals(newest, state.posts[1])
        assertEquals(emptyList<TimelineGap>(), state.gaps)
        assertEquals("5000000000000008", state.nextCursor)
    }

    @Test
    fun `offline refresh keeps cached posts and creates one group scoped gap`() {
        val existing = listOf(status("7"), status("9"))
        val state = engine.mergeRefreshPage(existing, emptyList(), listOf(status("100"), status("10")), "8")
        assertEquals(listOf("100", "10", "9", "7"), state.posts.map { it.id })
        val gap = state.gaps.single()
        assertEquals("friends", gap.feedKey)
        assertEquals("10", gap.upperStatusId)
        assertEquals("9", gap.lowerStatusId)
        assertEquals(state.gaps, engine.mergeRefreshPage(state.posts, state.gaps, listOf(status("100")), "10").gaps)
        val other = ReverseTimelineEngine("group-a").mergeRefreshPage(existing, emptyList(), listOf(status("10")), "8")
        assertFalse(gap.gapId == other.gaps.single().gapId)
    }

    @Test
    fun `gap fill narrows only the selected gap and clears its loading state`() {
        val selected = TimelineGap("selected", "friends", "100", "70", isLoading = true)
        val other = TimelineGap("other", "friends", "70", "50")
        val posts = listOf(status("100"), status("70"), status("50"))
        val state = ReverseTimelineState(posts, listOf(selected, other), "49")
        val filled = engine.mergeGapFillPage(state, "selected", listOf(status("100"), status("90"), status("80")), "78")
        assertEquals(listOf("100", "90", "80", "70", "50"), filled.posts.map { it.id })
        assertEquals(
            listOf(selected.copy(upperStatusId = "80", isLoading = false, nextCursor = "78"), other),
            filled.gaps,
        )
        assertEquals(state.nextCursor, filled.nextCursor)
    }

    @Test
    fun `gap fill clears a covered empty or exhausted gap`() {
        val posts = listOf(status("100"), status("70"))
        val gaps = listOf(TimelineGap("one", "friends", "100", "70"))
        val touched = engine.mergeGapFillPage(posts, gaps, "one", listOf(status("70")), "69")
        assertEquals(emptyList<TimelineGap>(), touched.gaps)
        val covered = engine.mergeGapFillPage(posts, gaps, "one", listOf(status("69")), "60")
        val empty = engine.mergeGapFillPage(posts, gaps, "one", emptyList(), "80")
        val exhausted = engine.mergeGapFillPage(posts, gaps, "one", listOf(status("90")), null)
        val stalled =
            engine.mergeGapFillPage(
                posts,
                listOf(TimelineGap("one", "friends", "100", "70", nextCursor = "99")),
                "one",
                listOf(status("100")),
                "99",
            )
        assertEquals(emptyList<TimelineGap>(), covered.gaps)
        assertEquals(listOf("100", "70", "69"), covered.posts.map { it.id })
        assertEquals(emptyList<TimelineGap>(), empty.gaps)
        assertEquals(emptyList<TimelineGap>(), exhausted.gaps)
        assertEquals(emptyList<TimelineGap>(), stalled.gaps)
        assertEquals(gaps, engine.mergeGapFillPage(posts, gaps, "unknown", listOf(status("90")), null).gaps)
    }

    @Test
    fun `refresh closes a previous gap when its page spans both sides`() {
        val posts = listOf(status("100"), status("70"))
        val gap = TimelineGap("one", "friends", "100", "70")
        val state = engine.mergeRefreshPage(posts, listOf(gap), listOf(status("101"), status("90"), status("70")), "69")
        assertEquals(emptyList<TimelineGap>(), state.gaps)
        assertEquals(listOf("101", "100", "90", "70"), state.posts.map { it.id })
    }

    @Test
    fun `display direction determines which gap boundary is adjacent and anchors stay exact`() {
        val posts = listOf(status("70"), status("100"), status("111"), status("50"))
        val gap = TimelineGap("one", "friends", "100", "70")
        val anchor = FeedReadAnchor("friends", "70", 42, 10L)
        val newest = engine.buildDisplayList(posts, listOf(gap), FeedSortOrder.NewestFirst)
        val oldest = engine.buildDisplayList(posts, listOf(gap), FeedSortOrder.OldestFirst)
        assertEquals(listOf("111", "100", "one", "70", "50"), newest.map(::entryId))
        assertEquals(listOf("50", "70", "one", "100", "111"), oldest.map(::entryId))
        assertEquals(3, engine.resolveAnchorIndex(newest, anchor))
        assertEquals(1, engine.resolveAnchorIndex(oldest, anchor))
        assertNull(engine.resolveAnchorIndex(oldest, anchor.copy(feedKey = "group-a")))
        assertNull(engine.resolveAnchorIndex(oldest, anchor.copy(anchorStatusId = "one")))
    }

    @Test
    fun `new refresh posts follow the anchor in reverse layout so they appear above it`() {
        val existing = listOf(status("100"), status("90"), status("80"))
        val anchor = FeedReadAnchor("friends", "90", 42, 10L)
        val before = engine.buildDisplayList(existing, emptyList(), FeedSortOrder.OldestFirst)
        val merged = engine.mergeRefreshPage(existing, emptyList(), listOf(status("110"), status("100")), "89")
        val after = engine.buildDisplayList(merged.posts, merged.gaps, FeedSortOrder.OldestFirst)
        val beforeIndex = engine.resolveAnchorIndex(before, anchor)
        val afterIndex = engine.resolveAnchorIndex(after, anchor)
        assertEquals(beforeIndex, afterIndex)
        assertEquals(listOf("80", "90", "100", "110"), after.map(::entryId))
    }

    @Test
    fun `numeric identity deduplicates and malformed IDs have deterministic lexical order`() {
        val posts = listOf(status("legacy-a"), status("9"), status("legacy-b"), status("009"), status("10"))
        val newest = engine.buildDisplayList(posts, emptyList(), FeedSortOrder.NewestFirst)
        assertEquals(listOf("10", "9", "legacy-b", "legacy-a"), newest.map(::entryId))
    }

    private fun entryId(entry: TimelineEntry): String =
        when (entry) {
            is TimelineEntry.Post -> entry.status.id
            is TimelineEntry.Gap -> entry.gap.gapId
        }
}
