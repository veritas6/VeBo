package com.weiboreopen.app.ui.detail

import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.core.Author
import com.weiboreopen.core.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailUiStateTest {
    private val author = Author("user-1", "小李", null)
    private val summary = listOf(TextSpan.Plain("摘要"))
    private val fullText = listOf(TextSpan.Plain("完整长文"))
    private val status = StatusCardItem("status-1", author, "刚刚", summary, isLongText = true)

    @Test
    fun `complete long text replaces summary as soon as it arrives`() {
        val pending = StatusDetailItem(status)
        assertEquals(summary, pending.displaySpans)
        assertTrue(pending.needsLongText)
        val loaded = pending.copy(longTextSpans = fullText)
        assertEquals(fullText, loaded.displaySpans)
        assertFalse(loaded.needsLongText)
    }

    @Test
    fun `regular status body stays authoritative`() {
        val regular = StatusDetailItem(status.copy(isLongText = false), longTextSpans = fullText)
        assertEquals(summary, regular.displaySpans)
        assertFalse(regular.needsLongText)
    }

    @Test
    fun `comment preview keeps two server ordered replies and the total never undercounts`() {
        val replies = (1..3).map { CommentItem("child-$it", author, summary, "刚刚") }
        val floor = CommentItem("floor", author, summary, "昨天", replies = replies, replyCount = 1)
        assertEquals(replies.take(2), floor.previewReplies)
        assertEquals(3L, floor.totalReplies)
        assertEquals(14L, floor.copy(replyCount = 14).totalReplies)
    }

    @Test
    fun `selected floor must belong to the current detail even if the previous floor has results`() {
        val floor = CommentItem("floor", author, summary, "昨天")
        val detail = DetailUiState(status = StatusDetailItem(status), comments = listOf(floor))
        assertEquals(floor, detail.copy(subFloor = SubFloorUiState("floor")).selectedFloor)
        assertNull(detail.copy(subFloor = SubFloorUiState("old-floor")).selectedFloor)
        assertEquals(CommentSort.Hot, detail.sort)
        assertEquals(CommentSort.Latest, detail.copy(sort = CommentSort.Latest).sort)
    }
}
