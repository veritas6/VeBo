package com.weiboreopen.app.ui.compose

import com.weiboreopen.core.Emoji
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeUiStateTest {
    @Test
    fun `empty and whitespace drafts are ineligible until a photo or text is present`() {
        val draft = ComposeUiState(text = "  ")
        assertFalse(draft.canSubmit)
        assertNull(draft.beginSubmission())
        assertTrue(draft.addImages(listOf("content://photos/1")).canSubmit)
        assertTrue(draft.editText("今天").canSubmit)
    }

    @Test
    fun `photo selection deduplicates in order and respects nine slots`() {
        val draft = ComposeUiState(imageUris = listOf("content://photos/3"))
        val selected = draft.addImages((1..10).map { "content://photos/$it" })
        assertEquals(listOf(3, 1, 2, 4, 5, 6, 7, 8, 9).map { "content://photos/$it" }, selected.imageUris)
        assertEquals(8, selected.removeImage("content://photos/4").imageUris.size)
    }

    @Test
    fun `comment options and reply drafts cannot carry incompatible attachments`() {
        val comment = ComposeUiState(mode = ComposeMode.Comment("status", "摘要"), text = "在读")
        val updated = comment.setAlsoRepost(true).setAlsoComment(true).addImages(listOf("content://photos/1"))
        assertTrue(updated.alsoRepost)
        assertFalse(updated.alsoComment)
        assertEquals(listOf("content://photos/1"), updated.imageUris)
        val reply = ComposeUiState(mode = ComposeMode.Reply("status", "comment", "小李"))
        assertFalse(reply.setAlsoRepost(true).alsoRepost)
        assertTrue(reply.addImages(listOf("content://photos/1")).imageUris.isEmpty())
        val repost = ComposeUiState(mode = ComposeMode.Repost("status", "摘要")).setAlsoComment(true)
        assertTrue(repost.alsoComment)
    }

    @Test
    fun `comment selection caps at one image and rejects oversized drafts`() {
        val comment = ComposeUiState(mode = ComposeMode.Comment("5", "fixture"))
        val first = "content://fixture/first"
        val second = "content://fixture/second"
        assertTrue(comment.canAddImages)
        assertFalse(comment.canSubmit)
        assertTrue(comment.editText("text only").canSubmit)
        val attached = comment.addImages(listOf("", first, second))
        assertEquals(listOf(first), attached.imageUris)
        assertFalse(attached.canAddImages)
        assertTrue(attached.canSubmit)
        assertEquals(attached, attached.addImages(listOf(second)))
        assertFalse(attached.copy(imageUris = listOf(first, second)).canSubmit)
        assertTrue(attached.removeImage(first).canAddImages)

        val modes = listOf(ComposeMode.Repost("5", "fixture"), ComposeMode.Reply("5", "10", "fixture"))
        modes.forEach { mode ->
            val state = ComposeUiState(mode = mode, text = "fixture")
            assertFalse(state.canAddImages)
            assertEquals(state, state.addImages(listOf(first)))
            assertFalse(state.copy(imageUris = listOf(first)).canSubmit)
        }
    }

    @Test
    fun `submission freezes editing and a rejected send preserves the whole draft for retry`() {
        val draft = ComposeUiState(text = "原文").addImages(listOf("content://photos/1"))
        val sending = requireNotNull(draft.beginSubmission())
        assertNull(sending.beginSubmission())
        assertSame(sending, sending.editText("重复"))
        assertSame(sending, sending.removeImage("content://photos/1"))
        assertSame(sending, sending.insertEmoji("[微笑]", 0, 0))

        val failed = sending.submissionFailed("网络暂时不可用")
        assertEquals(draft.copy(error = "网络暂时不可用"), failed)
        assertEquals(draft, requireNotNull(failed.beginSubmission()).copy(isSubmitting = false))
        assertNull(failed.editText("改过了").error)
    }

    @Test
    fun `draft snapshots preserve all fields and remove transient submission flags`() {
        val draft = ComposeUiState(ComposeMode.Repost("status", "原微博"), "想说的话").setAlsoComment(true)
        assertEquals(draft, requireNotNull(draft.beginSubmission()).asDraft())
        assertTrue(draft.hasDraft)
        assertFalse(ComposeUiState(text = "   ").hasDraft)
    }

    @Test
    fun `emoji insertion replaces the selected range and counts Unicode code points`() {
        val draft = ComposeUiState(text = "甲😀乙")
        assertEquals(3, draft.characterCount)
        val updated = draft.insertEmoji("[微笑]", 3, 1)
        assertEquals("甲[微笑]乙", updated.text)
        assertEquals(6, updated.characterCount)
        assertSame(draft, draft.insertEmoji("bad", 1, 3))
        assertEquals("甲[微笑]乙", draft.insertEmoji("[微笑]", 2, 3).text)
        assertEquals("甲😀乙#话题#", draft.insertText("#话题#", 20, 20).text)
    }

    @Test
    fun `emoji catalog puts known recently used codes first and searches the full catalog`() {
        val catalog =
            listOf(
                Emoji("[微笑]", "https://face.t.sinajs.cn/one.png"),
                Emoji("[大笑]", "https://face.t.sinajs.cn/two.png"),
                Emoji("[开心]", "https://face.t.sinajs.cn/three.png"),
            )
        val recent = listOf("[开心]", "[不存在]", "[开心]")
        assertEquals(listOf("[开心]", "[微笑]", "[大笑]"), filterEmoji(catalog, recent, " ").map(Emoji::shortcode))
        assertEquals(listOf("[微笑]", "[大笑]"), filterEmoji(catalog, recent, " 笑 ").map(Emoji::shortcode))
        assertTrue(filterEmoji(catalog, recent, "其他").isEmpty())
    }
}
