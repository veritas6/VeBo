package com.weiboreopen.app

import androidx.room.Room
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.FeedPage
import com.weiboreopen.core.LoopbackFixtureServer
import com.weiboreopen.core.Status
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RepostSubmissionRejectionTest {
    @Test
    fun `rejected repost retains draft until explicit retry creates exactly one original-linked row`() =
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
                    val controlDraft = saveControlDraft(editor, repository)
                    val before = repository.repostRows("1005")
                    val control = repository.repostRows("1004")
                    val text = "synthetic repost retry"
                    editor.open(ComposeMode.Repost("1005", "合成原博"))
                    val original =
                        withTimeout(5_000) { requireNotNull(editor.state.first { it != null }) }.editText(text)
                    editor.update(original)
                    server.failOnce(String("repost".toCharArray()))
                    editor.submit { sendDraft(application, repository, it, false) }
                    val rejected = withTimeout(5_000) { requireNotNull(editor.state.first { it?.error != null }) }
                    assertEquals(original.effectiveDraftId, rejected.effectiveDraftId)
                    assertEquals(original.mode, rejected.mode)
                    assertEquals(text, rejected.text)
                    assertFalse(rejected.isSubmitting)
                    assertEquals(0, editor.publishedCount)
                    val draft = repository.observeDrafts().first().single { it.id == original.effectiveDraftId }
                    assertEquals(DraftMode.Repost, draft.mode)
                    assertEquals("1005", draft.targetStatusId)
                    assertEquals(text, draft.text)
                    assertEquals(before, repository.repostRows("1005"))
                    assertEquals(control, repository.repostRows("1004"))
                    val restored = reopenBoth(editor, repository, controlDraft, original)
                    restored.submit { sendDraft(application, repository, it, false) }
                    withTimeout(5_000) { restored.state.first { it == null } }
                    assertEquals(1, restored.publishedCount)
                    val after = repository.repostRows("1005")
                    assertEquals(before, after.filterNot { it.text == text })
                    assertEquals("1005", after.single { it.text == text }.repost?.id)
                    assertEquals(control, repository.repostRows("1004"))
                    val remaining = repository.observeDrafts().first()
                    assertTrue(remaining.none { it.id == original.effectiveDraftId })
                    assertEquals(controlDraft.text, remaining.single().text)
                } finally {
                    database.close()
                }
            }
        }

    @Test
    fun legacyRepostUsesOnlyMatchingLocalCachedStatus() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val database = openLoopbackDatabase(app, true)
            try {
                val target =
                    LoopbackFixtureServer(app.assets).use { fixture ->
                        val repository =
                            WeiboRepository(
                                WeiboAjaxClient(fixture.origin, allowLoopback = true),
                                database,
                                WeiboPayloads(fixture.origin),
                            )
                        val result = repository.refresh("friends") as WeiboResult.Success<FeedPage>
                        result.value.posts.first { it.id == "1005" }
                    }
                MockWebServer().use { offline ->
                    offline.start()
                    val origin = offline.url("/").toString()
                    val repository =
                        WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), database, WeiboPayloads(origin))
                    repository.saveDraft(DraftPost("cached", DraftMode.Repost, target.id, text = "cached draft"))
                    repository.saveDraft(DraftPost("missing", DraftMode.Repost, "missing-id", text = "missing draft"))
                    val editor = DraftEditor(this, repository)
                    editor.openDraft("cached")
                    assertEquals(ComposeMode.Repost(target.id, target.targetSummary()), editor.state.value?.mode)
                    editor.close(persistDraft = false)
                    editor.openDraft("missing")
                    assertEquals(ComposeMode.Repost("missing-id", ""), editor.state.value?.mode)
                    assertEquals("missing draft", editor.state.value?.text)
                    assertEquals(0, offline.requestCount)
                }
            } finally {
                database.close()
            }
        }

    private suspend fun kotlinx.coroutines.CoroutineScope.reopenBoth(
        editor: DraftEditor,
        repository: WeiboRepository,
        control: ComposeUiState,
        original: ComposeUiState,
    ): DraftEditor {
        editor.close(persistDraft = false)
        val restored = DraftEditor(this, repository)
        restored.openDraft(control.effectiveDraftId)
        assertEquals(control.mode, restored.state.value?.mode)
        assertEquals(control.text, restored.state.value?.text)
        restored.close()
        restored.openDraft(original.effectiveDraftId)
        assertEquals(original.mode, restored.state.value?.mode)
        assertEquals(original.text, restored.state.value?.text)
        return restored
    }

    private suspend fun saveControlDraft(
        editor: DraftEditor,
        repository: WeiboRepository,
    ): ComposeUiState {
        editor.open(ComposeMode.Repost("1004", "独立控制原博"))
        val draft = withTimeout(5_000) { requireNotNull(editor.state.first { it != null }) }.editText("control draft")
        editor.update(draft)
        editor.close()
        withTimeout(5_000) { repository.observeDrafts().first { rows -> rows.any { it.id == draft.effectiveDraftId } } }
        return draft
    }

    private suspend fun WeiboRepository.repostRows(statusId: String): List<Status> =
        (statusReposts(statusId) as WeiboResult.Success<FeedPage>).value.posts
}
