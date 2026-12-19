package com.weiboreopen.app

import android.content.ClipboardManager
import androidx.room.Room
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.app.ui.detail.commentReportUrl
import com.weiboreopen.core.LoopbackFixtureServer
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CommentRepostDraftAndClipboardTest {
    @Test
    fun commentRepostDraftsAreIsolatedFromNormalRepostAndPreserveEdits() =
        runBlocking {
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
                    val mode = ComposeMode.Repost("1005", "原博摘要")

                    editor.open(mode)
                    val normal = withTimeout(5_000) { requireNotNull(editor.state.first { it != null }) }
                    assertEquals("repost:1005", normal.effectiveDraftId)
                    assertFalse(normal.initialCursorAtStart)
                    editor.update(normal.editText("普通转发草稿"))
                    editor.close()

                    editor.openCommentRepost(mode, "301", "//@甲:主评论内容")
                    val c301 = withTimeout(5_000) { requireNotNull(editor.state.first { it != null }) }
                    assertEquals("repost-comment:1005:301", c301.effectiveDraftId)
                    assertEquals("//@甲:主评论内容", c301.text)
                    assertTrue(c301.initialCursorAtStart)
                    editor.update(c301.editText("赞同 //@甲:主评论内容"))
                    editor.close()

                    editor.openCommentRepost(mode, "401", "//@乙:回复 //@甲:主评论内容")
                    val c401 = withTimeout(5_000) { requireNotNull(editor.state.first { it != null }) }
                    assertEquals("repost-comment:1005:401", c401.effectiveDraftId)
                    assertEquals("//@乙:回复 //@甲:主评论内容", c401.text)
                    assertTrue(c401.initialCursorAtStart)
                    editor.close()

                    editor.openCommentRepost(mode, "301", "//@甲:主评论内容")
                    val restored301 = withTimeout(5_000) { requireNotNull(editor.state.first { it != null }) }
                    assertEquals("赞同 //@甲:主评论内容", restored301.text)
                    assertFalse(restored301.initialCursorAtStart)
                    editor.close()

                    editor.open(mode)
                    val restoredNormal = withTimeout(5_000) { requireNotNull(editor.state.first { it != null }) }
                    assertEquals("普通转发草稿", restoredNormal.text)
                    editor.close()
                } finally {
                    database.close()
                }
            }
        }

    @Test
    fun copyPlainTextWritesToClipboardAndReturnsTrue() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(ClipboardManager::class.java)
        assertNotNull(manager)
        assertTrue(context.copyPlainText("comment", "评论复制内容"))
        val copied =
            manager
                ?.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString()
        assertEquals("评论复制内容", copied)
        assertNull(commentReportUrl("not-numeric"))
    }
}
