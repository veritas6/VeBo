package com.weiboreopen.app

import androidx.room.Room
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.core.Comment
import com.weiboreopen.core.CommentPage
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.LoopbackFixtureServer
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CommentSubmissionRejectionTest {
    @Test
    fun `rejected root comment retains its original draft until explicit successful retry`() =
        runBlocking {
            exerciseRejection(
                ComposeMode.Comment(STATUS, "合成原博"),
                "comment-create",
                DraftMode.Comment,
                null,
            )
        }

    @Test
    fun `rejected floor reply retains its original target until explicit successful retry`() =
        runBlocking {
            exerciseRejection(
                ComposeMode.Reply(STATUS, FLOOR, "离线影像笔记"),
                "comment-reply",
                DraftMode.Reply,
                FLOOR,
            )
        }

    private suspend fun CoroutineScope.exerciseRejection(
        mode: ComposeMode,
        fault: String,
        draftMode: DraftMode,
        floor: String?,
    ) {
        val application = RuntimeEnvironment.getApplication()
        LoopbackFixtureServer(application.assets).use { server ->
            val database = Room.inMemoryDatabaseBuilder(application, WeiboDatabase::class.java).build()
            try {
                val repository =
                    WeiboRepository(
                        WeiboAjaxClient(server.origin, allowLoopback = true),
                        database,
                        WeiboPayloads(server.origin),
                    )
                val editor = DraftEditor(this, repository)
                val text = "synthetic $fault retry"
                val sentBefore = repository.sentComments("", 100, 0)
                val countBefore = (repository.detail(STATUS) as WeiboResult.Success).value.commentsCount
                val beforeRoot = repository.rows(null)
                val before = repository.rows(floor)
                assertTrue(before.none { it.text == text })
                editor.open(mode)
                val original = withTimeout(5_000) { requireNotNull(editor.state.first { it != null }) }.editText(text)
                editor.update(original)
                server.failOnce(fault)
                editor.submit { sendDraft(application, repository, it, false) }
                val rejected = withTimeout(5_000) { requireNotNull(editor.state.first { it?.error != null }) }
                assertFalse(rejected.isSubmitting)
                assertEquals(original.mode, rejected.mode)
                assertEquals(text, rejected.text)
                assertEquals(original.effectiveDraftId, rejected.effectiveDraftId)
                assertNotNull(rejected.error)
                assertEquals(0, editor.commentCount)
                val draft = repository.observeDrafts().first().single { it.id == original.effectiveDraftId }
                assertEquals(draftMode, draft.mode)
                assertEquals(STATUS, draft.targetStatusId)
                assertEquals(floor, draft.targetCommentId)
                assertEquals(text, draft.text)
                assertEquals(countBefore, (repository.detail(STATUS) as WeiboResult.Success).value.commentsCount)
                assertEquals(before, repository.rows(floor))
                assertEquals(beforeRoot, repository.rows(null))
                assertEquals(sentBefore, repository.sentComments("", 100, 0))

                editor.submit { sendDraft(application, repository, it, false) }
                withTimeout(5_000) { editor.state.first { it == null } }
                assertEquals(1, editor.commentCount)
                val after = repository.rows(floor)
                assertEquals(before.size + 1, after.size)
                assertEquals(1, after.count { it.text == text })
                assertEquals(before.map(Comment::id), after.filter { it.text != text }.map(Comment::id))
                if (floor != null) assertEquals(beforeRoot.map(Comment::id), repository.rows(null).map(Comment::id))
                val sent = repository.sentComments("", 100, 0)
                assertEquals(countBefore + 1, (repository.detail(STATUS) as WeiboResult.Success).value.commentsCount)
                assertTrue(repository.observeDrafts().first().none { it.id == original.effectiveDraftId })
                assertEquals(sentBefore.size + 1, sent.size)
                assertEquals(1, sent.count { it.text == text && it.statusId == STATUS })
                assertReopenedEmpty(editor, mode, original.effectiveDraftId)
            } finally {
                database.close()
            }
        }
    }

    private suspend fun assertReopenedEmpty(
        editor: DraftEditor,
        mode: ComposeMode,
        draftId: String,
    ) {
        editor.open(mode)
        val reopened = withTimeout(5_000) { requireNotNull(editor.state.first { it != null }) }
        assertEquals(draftId, reopened.effectiveDraftId)
        assertEquals("", reopened.text)
    }

    private suspend fun WeiboRepository.rows(floor: String?): List<Comment> {
        val page = if (floor == null) comments(STATUS, AUTHOR) else replies(STATUS, AUTHOR, floor)
        return (page as WeiboResult.Success<CommentPage>).value.comments
    }

    private companion object {
        const val STATUS = "1005"
        const val AUTHOR = "6005"
        const val FLOOR = "301"
    }
}
