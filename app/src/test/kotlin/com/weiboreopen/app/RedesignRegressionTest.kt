package com.weiboreopen.app

import android.database.sqlite.SQLiteException
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.core.ContentDeclaration
import com.weiboreopen.core.DraftEntity
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.FeedPreferenceEntity
import com.weiboreopen.core.FeedPreferences
import com.weiboreopen.core.PostVisibility
import com.weiboreopen.core.SentCommentEntity
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboComposer
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.engine.FeedSortOrder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class RedesignRegressionTest {
    private val application = RuntimeEnvironment.getApplication()
    private val room = WeiboDatabase.open(application, "redesign-test.db")

    @After
    fun closeRoom() {
        room.close()
        application.deleteDatabase("redesign-test.db")
    }

    @Test
    fun singleDraftTracksOnlyItsTargetAndEditorNeverReadsTheWholeBox() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository = WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room)
                val singleOnly =
                    object : WeiboComposer by repository {
                        override fun observeDrafts(): Nothing = error("single draft requested the entire box")
                    }
                val editor = DraftEditor(this, singleOnly)
                val mode = ComposeMode.Comment("1001", "fixture")
                val id = quickCommentDraftId(mode.statusId)
                val other = DraftPost("other", DraftMode.Publish, text = "unrelated", updatedAtMs = 1)
                repository.saveDraft(other)
                assertNull(repository.readDraft(id))
                val observed =
                    withTimeout(5_000) {
                        repository
                            .observeDraft(id)
                            .onEach { draft ->
                                if (draft == null) {
                                    editor.saveQuickComment(mode, "saved")
                                    editor.awaitQuickComment(mode.statusId)
                                } else {
                                    editor.openDraft(id)
                                    assertEquals("saved", editor.state.value?.text)
                                    repository.deleteDraft(id)
                                }
                            }.take(2)
                            .toList()
                    }
                assertEquals(listOf(null, "saved"), observed.map { it?.text })
                assertNull(repository.observeDraft(id).first())
                assertEquals(other, repository.readDraft("other"))
            }
        }

    @Test
    fun quickCommentDraftSurvivesReopenAndTransfersToFullEditor() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository =
                    WeiboRepository(
                        WeiboAjaxClient(origin, allowLoopback = true),
                        room,
                        WeiboPayloads(origin),
                    )
                val editor = DraftEditor(this, repository)
                val mode = ComposeMode.Comment("1001", "local fixture")
                editor.saveQuickComment(mode, "unfinished")
                editor.awaitQuickComment(mode.statusId)
                val id = quickCommentDraftId(mode.statusId)
                assertEquals(
                    "unfinished",
                    repository
                        .observeDrafts()
                        .first()
                        .single { it.id == id }
                        .text,
                )
                editor.openQuickComment(mode)
                val full = requireNotNull(editor.state.first { it != null })
                assertEquals("unfinished", full.text)
                assertEquals(id, full.effectiveDraftId)
                editor.close()
                editor.awaitQuickComment(mode.statusId)
                server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"ok":0,"msg":"synthetic failure"}"""))
                val result = repository.createComment(mode.statusId, "unfinished", draftId = id)
                assertEquals(false, result.success)
                assertEquals(
                    "unfinished",
                    repository
                        .observeDrafts()
                        .first()
                        .single { it.id == id }
                        .text,
                )
            }
        }

    @Test
    fun newDraftPreservesPreviousDraftAndRejectsLateEditorCallback() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository =
                    WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
                val editor = DraftEditor(this, repository)
                editor.openNewPost()
                val a =
                    requireNotNull(editor.state.value).copy(text = "draft A", imageUris = listOf("content://fixture/a"))
                editor.update(a)
                editor.switchFromDraftBox(null)
                val b =
                    requireNotNull(editor.state.value).copy(text = "draft B", imageUris = listOf("content://fixture/b"))
                editor.update(b)
                editor.update(a.copy(text = "late A", imageUris = listOf("content://fixture/late")))
                assertEquals(b, editor.state.value)
                val savedA = repository.observeDrafts().first().single { it.id == a.effectiveDraftId }
                editor.switchFromDraftBox(savedA)
                assertEquals(a.text, editor.state.value?.text)
                assertEquals(a.imageUris, editor.state.value?.imageUris)
                val stored = repository.observeDrafts().first().associateBy { it.id }
                assertEquals(a.text to a.imageUris, stored[a.effectiveDraftId]?.let { it.text to it.imageUris })
                assertEquals(b.text to b.imageUris, stored[b.effectiveDraftId]?.let { it.text to it.imageUris })
            }
        }

    @Test
    fun videoAndAiDeclarationStayWithTheirDraftAndNeverSubmitWithoutSupportedContract() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository =
                    WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
                val editor = DraftEditor(this, repository)
                editor.openNewPost()
                val a =
                    requireNotNull(editor.state.value)
                        .editText("draft A")
                        .setVideo("file:///fixture/a.mp4", "first-video.mp4")
                        .setDeclaration(ContentDeclaration.AiGenerated)
                editor.update(a)
                assertFalse(a.canSubmit)
                assertNull(a.beginSubmission())
                editor.switchFromDraftBox(null)
                val b = requireNotNull(editor.state.value).editText("draft B")
                editor.update(b)
                assertEquals(null, b.videoUri)
                assertNull(b.videoDisplayName)
                assertEquals(ContentDeclaration.Unselected, b.declaration)
                val savedA = repository.observeDrafts().first().single { it.id == a.effectiveDraftId }
                editor.switchFromDraftBox(savedA)
                val restored = requireNotNull(editor.state.value)
                assertEquals(a, restored)
                val blocked = publishDraft(application, repository, restored, a.effectiveDraftId, false)
                assertFalse(blocked.success)
                assertEquals(0, server.requestCount)
                val noVideo = restored.setVideo(null)
                assertFalse(noVideo.canSubmit)
                val cleared = noVideo.setDeclaration(ContentDeclaration.Unselected)
                assertEquals(true, cleared.canSubmit)
                editor.update(cleared)
                editor.switchFromDraftBox(null)
                val stored = repository.observeDrafts().first().single { it.id == a.effectiveDraftId }
                editor.switchFromDraftBox(stored)
                assertEquals(null, editor.state.value?.videoUri)
                assertNull(editor.state.value?.videoDisplayName)
                assertEquals(ContentDeclaration.Unselected, editor.state.value?.declaration)
            }
        }

    @Test
    fun restoredVideoOnlyBlocksSubmissionUntilRemoved() =
        runBlocking { verifyUnsupportedDraft(video = true, ai = false) }

    @Test
    fun restoredAiOnlyBlocksSubmissionUntilRemoved() = runBlocking { verifyUnsupportedDraft(video = false, ai = true) }

    @Test
    fun restoredVideoAndAiBlockSubmissionUntilBothRemoved() =
        runBlocking { verifyUnsupportedDraft(video = true, ai = true) }

    private suspend fun verifyUnsupportedDraft(
        video: Boolean,
        ai: Boolean,
    ) = coroutineScope {
        MockWebServer().use { server ->
            val origin = server.url("/").toString().trimEnd('/')
            val repository = WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
            val editor = DraftEditor(this, repository)
            editor.openNewPost()
            val draft =
                requireNotNull(editor.state.value)
                    .editText("synthetic private draft")
                    .setVisibility(PostVisibility.OnlyMe)
                    .setVideo(if (video) "file:///fixture/video.mp4" else null, "fixture.mp4")
                    .setDeclaration(if (ai) ContentDeclaration.AiGenerated else ContentDeclaration.Unselected)
            editor.update(draft)
            editor.switchFromDraftBox(null)
            val saved = repository.observeDrafts().first().single()
            editor.switchFromDraftBox(saved)
            val restored = requireNotNull(editor.state.value)
            assertEquals(draft, restored)
            server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"id":"7001"}}"""))
            assertFalse(publishDraft(application, repository, restored, restored.effectiveDraftId, false).success)
            var submissions = 0
            val send: suspend (com.weiboreopen.app.ui.compose.ComposeUiState) -> String? = { state ->
                submissions++
                val result = publishDraft(application, repository, state, state.effectiveDraftId, false)
                if (result.success) null else "synthetic publish failure"
            }
            editor.submit(send)
            assertEquals(restored, editor.state.value)
            assertEquals(saved, repository.observeDrafts().first().single())
            assertEquals(0, submissions)
            assertEquals(0, server.requestCount)
            assertEquals(0, editor.publishedCount)

            editor.update(restored.setVideo(null).setDeclaration(ContentDeclaration.Unselected))
            editor.submit(send)
            withTimeout(5_000) { editor.state.first { it == null } }
            assertEquals(1, submissions)
            assertEquals(1, editor.publishedCount)
            assertEquals(1, server.requestCount)
            val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("POST", request.method)
            assertEquals("/ajax/statuses/update", request.path)
            assertEquals("""{"status":"synthetic private draft","pic_id":"","visible":"1"}""", request.body.readUtf8())
            assertEquals(emptyList<com.weiboreopen.core.DraftPost>(), repository.observeDrafts().first())
        }
    }

    @Test
    fun unknownStoredAudienceRequiresExplicitSelectionBeforeAnyRequest() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository =
                    WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
                room.drafts().putDraft(
                    DraftEntity("unknown", "Publish", null, null, "retain draft", 1, """{"visibility":"Group"}"""),
                )
                val editor = DraftEditor(this, repository)
                val storedDraft = repository.observeDrafts().first().single()
                editor.openDraft(storedDraft.id)
                val restored = requireNotNull(editor.state.value)
                assertNull(restored.visibility)
                assertFalse(restored.canSubmit)
                assertFalse(publishDraft(application, repository, restored, restored.effectiveDraftId, false).success)
                editor.submit { error("Unknown audience must not submit") }
                assertEquals(0, server.requestCount)
                editor.switchFromDraftBox(null)
                val saved = repository.observeDrafts().first().single()
                assertNull(saved.visibility)
                assertEquals("retain draft", saved.text)
                editor.switchFromDraftBox(saved)
                editor.update(requireNotNull(editor.state.value).setVisibility(PostVisibility.OnlyMe))
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"id":"7001"}}"""))
                editor.submit { state ->
                    val result = publishDraft(application, repository, state, state.effectiveDraftId, false)
                    if (result.success) null else "发送失败"
                }
                withTimeout(5_000) { editor.state.first { it == null } }
                assertEquals(1, server.requestCount)
                val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertEquals("""{"status":"retain draft","pic_id":"","visible":"1"}""", request.body.readUtf8())
                assertTrue(repository.observeDrafts().first().isEmpty())
            }
        }

    @Test
    fun unknownAudienceObjectPreservesBothDraftsAndTheirAttachments() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository =
                    WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
                val unknown = """{"visibility":{"groupId":"fixture"},"images":["content://fixture/a"]}"""
                val known = """{"visibility":"CloseFriends","images":["content://fixture/b"]}"""
                room.drafts().putDraft(DraftEntity("a", "Publish", null, null, "draft A", 1, unknown))
                room.drafts().putDraft(DraftEntity("b", "Publish", null, null, "draft B", 2, known))
                val drafts = repository.observeDrafts().first().associateBy { it.id }
                assertEquals(setOf("a", "b"), drafts.keys)
                val editor = DraftEditor(this, repository)
                editor.openDraft(drafts.getValue("a").id)
                val a = requireNotNull(editor.state.value)
                assertEquals("draft A", a.text)
                assertEquals(listOf("content://fixture/a"), a.imageUris)
                assertNull(a.visibility)
                assertFalse(a.canSubmit)
                assertFalse(publishDraft(application, repository, a, a.effectiveDraftId, false).success)
                editor.submit { error("Unconfirmed audience must not upload or publish") }
                assertEquals(0, server.requestCount)
                editor.switchFromDraftBox(drafts.getValue("b"))
                val b = requireNotNull(editor.state.value)
                assertEquals("draft B", b.text)
                assertEquals(listOf("content://fixture/b"), b.imageUris)
                assertEquals(PostVisibility.CloseFriends, b.visibility)
                val restored = repository.observeDrafts().first().single { it.id == "a" }
                editor.switchFromDraftBox(restored)
                assertEquals(a, editor.state.value)
                assertEquals(0, server.requestCount)
                val retainedB = repository.observeDrafts().first().single { it.id == "b" }
                assertEquals(b.text, retainedB.text)
                assertEquals(b.imageUris, retainedB.imageUris)
                assertEquals(b.visibility, retainedB.visibility)
            }
        }

    @Test
    fun rejectedPublishKeepsEachSelectedAudienceWithoutPublicRetry() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository =
                    WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
                val editor = DraftEditor(this, repository)
                for ((index, audience) in PostVisibility.entries.withIndex()) {
                    editor.openNewPost()
                    val draft = requireNotNull(editor.state.value).editText("draft $index").setVisibility(audience)
                    editor.update(draft)
                    editor.switchFromDraftBox(null)
                    editor.switchFromDraftBox(repository.observeDrafts().first().single())
                    assertEquals(draft, editor.state.value)
                    server.enqueue(MockResponse().setBody("""{"ok":0,"msg":"synthetic rejection"}"""))
                    editor.submit { state ->
                        val result = publishDraft(application, repository, state, state.effectiveDraftId, false)
                        if (result.success) null else "发送失败"
                    }
                    val rejected = withTimeout(5_000) { editor.state.first { it?.error != null } }
                    assertEquals(audience, rejected?.visibility)
                    assertEquals(draft.text, rejected?.text)
                    assertEquals(0, editor.publishedCount)
                    val persisted = repository.observeDrafts().first().single()
                    assertEquals(audience, persisted.visibility)
                    assertEquals(draft.text, persisted.text)
                    val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                    assertEquals("/ajax/statuses/update", request.path)
                    val visible = if (audience == PostVisibility.Public) "" else ",\"visible\":\"${audience.apiValue}\""
                    assertEquals("""{"status":"draft $index","pic_id":""$visible}""", request.body.readUtf8())
                    assertEquals(index + 1, server.requestCount)
                    editor.close(persistDraft = false)
                    room.drafts().deleteDraft(persisted.id)
                }
            }
        }

    @Test
    fun videoNamesFollowTheirOwnDraftAndAreClearedOnReplacement() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository =
                    WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
                val editor = DraftEditor(this, repository)
                editor.openNewPost()
                val a = requireNotNull(editor.state.value).setVideo("file:///fixture/a.mp4", "red.mp4")
                editor.update(a)
                editor.switchFromDraftBox(null)
                val b = requireNotNull(editor.state.value).setVideo("file:///fixture/b.mp4", "blue.mp4")
                editor.update(b)
                editor.switchFromDraftBox(repository.observeDrafts().first().single { it.id == a.effectiveDraftId })
                assertEquals(a, editor.state.value)
                editor.switchFromDraftBox(repository.observeDrafts().first().single { it.id == b.effectiveDraftId })
                assertEquals(b, editor.state.value)
                val replacement = requireNotNull(editor.state.value).setVideo("file:///fixture/c.mp4")
                assertNull(replacement.videoDisplayName)
                editor.update(replacement)
                editor.switchFromDraftBox(null)
                val reopened = repository.observeDrafts().first().single { it.id == b.effectiveDraftId }
                editor.switchFromDraftBox(reopened)
                assertEquals(replacement, editor.state.value)
            }
        }

    @Test
    fun draftSwitchFailureKeepsTheCurrentEditorAndAllowsRetry() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository =
                    WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
                var fail = true
                val composer =
                    object : com.weiboreopen.core.WeiboComposer by repository {
                        override suspend fun saveDraft(draft: com.weiboreopen.core.DraftPost) {
                            if (fail) throw SQLiteException("synthetic storage failure")
                            repository.saveDraft(draft)
                        }
                    }
                val editor = DraftEditor(this, composer)
                editor.openNewPost()
                val current =
                    requireNotNull(editor.state.value).copy(text = "retain", imageUris = listOf("content://fixture/a"))
                editor.update(current)
                editor.switchFromDraftBox(null)
                assertEquals(current.copy(error = "草稿未保存，请重试"), editor.state.value)
                fail = false
                editor.switchFromDraftBox(null)
                assertEquals("", editor.state.value?.text)
                val saved = repository.observeDrafts().first().single { it.id == current.effectiveDraftId }
                assertEquals(current.text to current.imageUris, saved.text to saved.imageUris)
            }
        }

    @Test
    fun sentCommentHistoryOnlyRecordsConfirmedWritesAndSupportsSearchAndPaging() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository =
                    WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
                server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"ok":0,"msg":"synthetic failure"}"""))
                assertEquals(false, repository.createComment("1005", "failed record").success)
                assertEquals(emptyList<com.weiboreopen.core.SentCommentEntity>(), repository.sentComments("", 20, 0))
                repeat(22) { i ->
                    server.enqueue(
                        okhttp3.mockwebserver.MockResponse().setBody("""{"ok":1,"data":{"id":${3000 + i}}}"""),
                    )
                    assertEquals(
                        true,
                        repository.replyComment("1005", "301", "sample-${i.toString().padStart(2, '0')}").success,
                    )
                }
                val first = repository.sentComments("sample-", 20, 0)
                val second = repository.sentComments("sample-", 20, 20)
                assertEquals(20, first.size)
                assertEquals(2, second.size)
                assertEquals(22, (first + second).map { it.id }.distinct().size)
                assertEquals("1005", repository.sentComments("sample-21", 20, 0).single().statusId)
                assertEquals(
                    emptyList<com.weiboreopen.core.SentCommentEntity>(),
                    repository.sentComments("failed", 20, 0),
                )
            }
        }

    @Test
    fun retainedCommentOwnerObservesQuickSendWithoutSearchOrReentry() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository = WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room)
                val owner = MyActivityOwner(repository::observeSentComments) { error("comments are local") }
                val observer =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        owner.observeComments("", owner.commentLimit)
                    }
                awaitCommentState { !owner.loading }
                assertTrue(owner.comments.isEmpty())
                server.enqueue(MockResponse().setBody("""{"ok":0,"msg":"synthetic failure"}"""))
                assertFalse(repository.createComment("1005", "failed").success)
                assertTrue(repository.sentComments("", 20, 0).isEmpty())
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"id":2000}}"""))
                assertTrue(repository.createComment("1005", "quick comment").success)
                awaitCommentState { owner.comments.singleOrNull()?.id == "2000" }
                assertEquals("1005", owner.comments.single().statusId)
                assertEquals("quick comment", owner.comments.single().text)
                assertEquals("", owner.query)
                assertEquals(2, server.requestCount)
                observer.cancelAndJoin()
            }
        }

    @Test
    fun retainedCommentWindowKeepsQueryAndLoadedTailWhenNewerCommentArrives() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository = WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room)
                repeat(41) { i ->
                    room.sentComments().upsert(SentCommentEntity("$i", "1005", "match $i", i.toLong()))
                }
                val owner = MyActivityOwner(repository::observeSentComments) { error("comments are local") }
                owner.query = "match"
                var observer =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        owner.observeComments(owner.query, owner.commentLimit)
                    }
                awaitCommentState { !owner.loading && owner.comments.size == 20 }
                owner.moreComments()
                observer.cancelAndJoin()
                observer =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        owner.observeComments(owner.query, owner.commentLimit)
                    }
                awaitCommentState { !owner.loading && owner.comments.size == 40 }
                val previousIds = owner.comments.map { it.id }
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"id":2000}}"""))
                assertTrue(repository.createComment("1005", "match new").success)
                awaitCommentState { owner.commentLimit == 41 }
                assertEquals(previousIds, owner.comments.map { it.id })
                assertTrue(owner.hasMore)
                assertEquals("match", owner.query)
                observer.cancelAndJoin()
                observer =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        owner.observeComments(owner.query, owner.commentLimit)
                    }
                awaitCommentState { !owner.loading && owner.hasMore }
                assertEquals(listOf("2000") + previousIds, owner.comments.map { it.id })
                observer.cancelAndJoin()
            }
        }

    private suspend fun awaitCommentState(condition: () -> Boolean) {
        withTimeout(5_000) {
            while (!condition()) delay(10)
        }
    }

    @Test
    fun messageMuteIsAccountLocalAndReversible() {
        val filter = LocalStatusMessageFilter(application, "mute-a")
        filter.toggle("1005")
        assertEquals(setOf("1005"), LocalStatusMessageFilter(application, "mute-a").ids)
        assertEquals(emptySet<String>(), LocalStatusMessageFilter(application, "mute-b").ids)
        filter.toggle("1005")
        assertEquals(emptySet<String>(), LocalStatusMessageFilter(application, "mute-a").ids)
    }

    @Test
    fun groupLayoutIsPersistedPerAccountScope() {
        val a = GroupLayoutStore(application, "synthetic-a")
        val b = GroupLayoutStore(application, "synthetic-b")
        val selected = GroupLayout(setOf("system"), listOf("2", "1"))
        a.save(selected)
        assertEquals(selected, GroupLayoutStore(application, "synthetic-a").load())
        assertEquals(GroupLayout(), b.load())
    }

    @Test
    fun groupOrderInheritsHomeAndExistingGroupsKeepTheirCursor() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository =
                    WeiboRepository(
                        WeiboAjaxClient(origin, allowLoopback = true),
                        room,
                        WeiboPayloads(origin),
                    )
                val oldest = FeedSortOrder.OldestFirst
                repository.setFeedPreferences(HOME_FEED, FeedPreferences(oldest))
                assertEquals(
                    oldest,
                    repository
                        .observeFeed("group:new")
                        .first()
                        .preferences.sortOrder,
                )
                room.feedState().putPreference(
                    FeedPreferenceEntity("group:old", FeedSortOrder.NewestFirst.name, false, "cursor", true),
                )
                room.feedState().updateGroupSortOrder(oldest.name)
                val group = repository.observeFeed("group:old").first()
                assertEquals(oldest, group.preferences.sortOrder)
                assertEquals("cursor", group.nextCursor)
                assertEquals(false, group.preferences.filterAds)
            }
        }
}
