package com.weiboreopen.app.ui.compose

import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.PostVisibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class ComposeExtensionsTest {
    @Test
    fun `visibility defaults public and only changes new posts`() {
        val state = ComposeUiState()
        assertEquals(PostVisibility.Public, state.visibility)
        assertFalse(state.hasDraft)
        val privateState = state.setVisibility(PostVisibility.OnlyMe)
        assertTrue(privateState.hasDraft)
        assertFalse(privateState.canSubmit)
        assertFalse(privateState.setVisibility(PostVisibility.Public).hasDraft)
        val comment = state.copy(mode = ComposeMode.Comment("status", "摘要"))
        assertSame(comment, comment.setVisibility(PostVisibility.Followers))
    }

    @Test
    fun `reordering is immutable and checks both bounds`() {
        val draft = ComposeUiState(imageUris = listOf("one", "two", "three"))
        assertEquals(listOf("two", "three", "one"), draft.moveImage(0, 2).imageUris)
        assertEquals(listOf("three", "one", "two"), draft.moveImage(2, 0).imageUris)
        assertSame(draft, draft.moveImage(-1, 0))
        assertSame(draft, draft.moveImage(0, 3))
        assertSame(draft, draft.moveImage(1, 1))
        assertEquals(listOf("one", "two", "three"), draft.imageUris)
    }

    @Test
    fun `mentions replace selection and submitting drafts stay frozen`() {
        val draft = ComposeUiState(text = "甲😀乙", imageUris = listOf("one", "two"))
        assertEquals("甲@小李 乙", draft.insertMention(" @小李 ", 3, 2).text)
        assertEquals("甲😀乙@小李 ", draft.insertMention("小李", 99, 99).text)
        val sending = requireNotNull(draft.beginSubmission())
        assertSame(sending, sending.insertMention("小李", 0, 0))
        assertSame(sending, sending.moveImage(0, 1))
        assertSame(sending, sending.setVisibility(PostVisibility.OnlyMe))
    }

    @Test
    fun `draft previews and timestamps are readable`() {
        val draft = DraftPost("draft", DraftMode.Publish, text = "  正文  ", imageUris = listOf("one", "two"))
        assertEquals("正文", draftPreview(draft))
        assertEquals("仅包含 2 张图片", draftPreview(draft.copy(text = "  ")))
        assertEquals("没有正文", draftPreview(draft.copy(text = "", imageUris = emptyList())))
        assertEquals(listOf("发布", "评论", "回复", "转发"), DraftMode.entries.map(::draftModeLabel))
        assertEquals("1970-01-01 00:01", draftTimestamp(60_000, ZoneOffset.UTC))
        assertEquals("更新时间未知", draftTimestamp(0))
    }
}
