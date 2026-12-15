package com.weiboreopen.app

import android.net.Uri
import androidx.room.Room
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Base64
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommentPictureDraftTest {
    @Test
    fun editorSendsPictureIdAndKeepsAttachmentUntilCommentSucceeds() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val image = Uri.parse("content://fixture/picture.png")
            shadowOf(app.contentResolver).registerInputStreamSupplier(image) {
                Base64.getDecoder().decode(TEST_PNG).inputStream()
            }
            val imageUri = image.toString()
            val database = Room.inMemoryDatabaseBuilder(app, WeiboDatabase::class.java).build()
            try {
                MockWebServer().use { server ->
                    val repository =
                        WeiboRepository(WeiboAjaxClient(server.url("/").toString(), allowLoopback = true), database)
                    assertTrue(repository.observeDrafts().first().isEmpty())
                    val released = mutableListOf<String>()
                    val editor = DraftEditor(this, repository) { uris, _ -> released.addAll(uris) }
                    val mode = ComposeMode.Comment("5", "fixture")
                    editor.open(mode)
                    val original = requireNotNull(withTimeout(5_000) { editor.state.first { it != null } })
                    val draft = original.editText("hello").addImages(listOf(imageUri))
                    assertEquals(listOf(imageUri), draft.imageUris)
                    editor.update(draft)

                    server.enqueue(response("""{"ok":0}"""))
                    submitFixturePicture(editor, repository)
                    assertFailedEditorDraft(editor, repository, draft)
                    assertEquals("/ajax/statuses/uploadPic", server.request().path)
                    assertEquals(1, server.requestCount)
                    assertTrue(released.isEmpty())

                    server.enqueue(response("""{"ok":1,"data":{"pid":"upload123"}}"""))
                    server.enqueue(response("""{"ok":0}"""))
                    submitFixturePicture(editor, repository)
                    assertFailedEditorDraft(editor, repository, draft)
                    assertPictureComment(server, "upload123")
                    assertTrue(released.isEmpty())

                    server.enqueue(response("""{"ok":1,"data":{"pid":"upload456"}}"""))
                    server.enqueue(response("""{"ok":1,"data":{"id":"1001"}}"""))
                    submitFixturePicture(editor, repository)
                    withTimeout(5_000) { editor.state.first { it == null } }
                    assertPictureComment(server, "upload456")
                    assertEquals(5, server.requestCount)
                    assertTrue(repository.observeDrafts().first().isEmpty())
                    assertEquals(listOf(imageUri), released)
                    assertEquals(1, editor.commentCount)
                }
            } finally {
                database.close()
            }
        }

    @Test
    fun pictureCommentKeepsDraftAcrossUploadAndSubmitFailures() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val database = Room.inMemoryDatabaseBuilder(app, WeiboDatabase::class.java).build()
            try {
                MockWebServer().use { server ->
                    val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                    val repository = WeiboRepository(api, database)
                    val draft =
                        DraftPost(
                            "comment:5",
                            DraftMode.Comment,
                            "5",
                            imageUris = listOf("content://test/image"),
                        )
                    repository.saveDraft(draft)
                    val picture = Base64.getDecoder().decode(TEST_PNG)

                    server.enqueue(response("""{"ok":0}"""))
                    assertFalse(repository.createComment("5", "hello", commentImageBytes = picture).success)
                    assertEquals("/ajax/statuses/uploadPic", server.request().path)
                    assertEquals(1, server.requestCount)
                    assertSavedDraft(repository, draft)

                    server.enqueue(response("""{"ok":1,"data":{"pid":"upload123"}}"""))
                    server.enqueue(response("""{"ok":0}"""))
                    assertFalse(repository.createComment("5", "hello", commentImageBytes = picture).success)
                    assertEquals("/ajax/statuses/uploadPic", server.request().path)
                    assertEquals("id=5&comment=hello&is_repost=0&pic_id=upload123", server.request().body.readUtf8())
                    assertSavedDraft(repository, draft)

                    server.enqueue(response("""{"ok":1,"data":{"id":"1001"}}"""))
                    assertTrue(repository.createComment("5", "hello", picId = "upload123").success)
                    assertEquals("/ajax/comments/create", server.request().path)
                    assertTrue(repository.observeDrafts().first().isEmpty())
                    assertEquals(4, server.requestCount)
                }
            } finally {
                database.close()
            }
        }

    @Test
    fun clearingInlineQuickCommentTextKeepsExpandedEditorAttachment() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val database = Room.inMemoryDatabaseBuilder(app, WeiboDatabase::class.java).build()
            try {
                MockWebServer().use { server ->
                    val repository =
                        WeiboRepository(WeiboAjaxClient(server.url("/").toString(), allowLoopback = true), database)
                    val editor = DraftEditor(this, repository)
                    val mode = ComposeMode.Comment("5", "fixture")
                    val original =
                        ComposeUiState(
                            mode = mode,
                            text = "hello",
                            imageUris = listOf("content://fixture/picture"),
                            alsoRepost = true,
                            draftId = quickCommentDraftId(mode.statusId),
                        )
                    repository.saveDraft(original.toDraft())
                    editor.saveQuickComment(mode, "")
                    editor.awaitQuickComment(mode.statusId)
                    editor.openQuickComment(mode)
                    val reopened = requireNotNull(withTimeout(5_000) { editor.state.first { it != null } })
                    assertEquals(original.copy(text = ""), reopened)
                    assertEquals(0, server.requestCount)
                }
            } finally {
                database.close()
            }
        }

    private suspend fun assertSavedDraft(
        repository: WeiboRepository,
        draft: DraftPost,
    ) {
        val saved = repository.observeDrafts().first().single()
        assertEquals(draft.copy(text = "hello", updatedAtMs = saved.updatedAtMs), saved)
    }

    private fun submitFixturePicture(
        editor: DraftEditor,
        repository: WeiboRepository,
    ) {
        editor.submit { state ->
            sendDraft(RuntimeEnvironment.getApplication(), repository, state, compressJpegUploads = false)
        }
    }

    private suspend fun assertFailedEditorDraft(
        editor: DraftEditor,
        repository: WeiboRepository,
        draft: ComposeUiState,
    ) {
        val failed = requireNotNull(withTimeout(5_000) { editor.state.first { it?.error != null } })
        assertEquals(draft, failed.asDraft())
        assertEquals(0, editor.commentCount)
        assertSavedDraft(repository, draft.toDraft())
    }

    private fun assertPictureComment(
        server: MockWebServer,
        pictureId: String,
    ) {
        assertEquals("/ajax/statuses/uploadPic", server.request().path)
        val comment = server.request()
        assertEquals("/ajax/comments/create", comment.path)
        assertEquals("id=5&comment=hello&is_repost=0&pic_id=$pictureId", comment.body.readUtf8())
    }

    private fun response(body: String): MockResponse = MockResponse().setBody(body)

    private fun MockWebServer.request(): RecordedRequest = requireNotNull(takeRequest(5, TimeUnit.SECONDS))

    private companion object {
        const val TEST_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aB1sAAAAASUVORK5CYII="
    }
}
