package com.weiboreopen.app

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.core.ContentDeclaration
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.PostVisibility
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboComposer
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DraftRestartIsolationTest {
    @Test
    fun `explicit valid isolated trial is required for persistent fixture storage`() {
        val trial = "a".repeat(32)
        assertNull(persistentFixtureScope(false, trial))
        assertNull(persistentFixtureScope(true, null))
        assertNull(persistentFixtureScope(true, "../invalid"))
        assertEquals("loopback-isolated-$trial", persistentFixtureScope(true, trial))
    }

    @Test
    fun `disk reopen retains two drafts`() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val trial = requireNotNull(persistentFixtureScope(true, "a".repeat(32)))
            val other = requireNotNull(persistentFixtureScope(true, "b".repeat(32)))
            val media = TestDraftMedia(app)
            MockWebServer().use { server ->
                try {
                    val saved =
                        withDatabase(app, trial) { database ->
                            val editor = editor(app, trial, server, database, this)
                            saveBoth(editor, media, trial).also { injectLegacyAudience(database, it.first) }
                        }
                    media.closePickerAccess()
                    withDatabase(app, other) { database ->
                        assertTrue(repository(server, database).observeDrafts().first().isEmpty())
                    }
                    withDatabase(app, null) { database ->
                        assertTrue(repository(server, database).observeDrafts().first().isEmpty())
                    }
                    withDatabase(app, trial) { database ->
                        checkRecoveredAndPublish(trial, server, database, saved, media, this)
                    }
                    assertEquals(2, server.requestCount)
                } finally {
                    for (scope in listOf(trial, other)) {
                        app.deleteDatabase("weibo-$scope-v1.db")
                        clearAccountSharedDraftFiles(app, scope)
                    }
                }
            }
        }

    @Test
    fun `delete must not resurrect draft`() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val trial = requireNotNull(persistentFixtureScope(true, "f".repeat(32)))
            MockWebServer().use { server ->
                try {
                    withDatabase(app, trial) { database ->
                        val repository = repository(server, database)
                        val saving = CompletableDeferred<Unit>()
                        val release = CompletableDeferred<Unit>()
                        val committed = CompletableDeferred<Unit>()
                        val composer =
                            object : WeiboComposer by repository {
                                override suspend fun saveDraft(draft: DraftPost) {
                                    if (draft.text == "late save") {
                                        saving.complete(Unit)
                                        release.await()
                                        repository.saveDraft(draft)
                                        committed.complete(Unit)
                                    } else {
                                        repository.saveDraft(draft)
                                    }
                                }
                            }
                        val editor = DraftEditor(this, composer)
                        editor.openNewPost()
                        editor.update(requireNotNull(editor.state.value).editText("saved"))
                        editor.switchFromDraftBox(null)
                        val saved = repository.observeDrafts().first().single()
                        editor.switchFromDraftBox(saved)
                        try {
                            editor.update(requireNotNull(editor.state.value).editText("late save"))
                            editor.close()
                            withTimeout(5_000) { saving.await() }
                            val deletion =
                                launch(start = CoroutineStart.UNDISPATCHED) {
                                    assertEquals(1, editor.deleteSavedDrafts(setOf(saved.id)))
                                }
                            assertTrue(deletion.isActive)
                            release.complete(Unit)
                            withTimeout(5_000) {
                                committed.await()
                                deletion.join()
                            }
                            assertTrue(repository.observeDrafts().first().isEmpty())
                        } finally {
                            release.complete(Unit)
                        }
                    }
                    withDatabase(app, trial) { database ->
                        assertTrue(repository(server, database).observeDrafts().first().isEmpty())
                    }
                } finally {
                    app.deleteDatabase("weibo-$trial-v1.db")
                }
            }
        }

    @Test
    fun `clear preserves active and shared files`() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val trial = requireNotNull(persistentFixtureScope(true, "1".repeat(32)))
            val media = TestDraftMedia(app)
            MockWebServer().use { server ->
                try {
                    withDatabase(app, trial) { database ->
                        val repository = repository(server, database)
                        val editor = editor(app, trial, server, database, this)
                        val files = copyDraftImagesToAccount(app, trial, listOf(media.firstImage, media.secondImage))
                        assertEquals(0, files.failedCount)
                        val (shared, unique) = files.uris.map { hostFileUri(it, media, trial) }
                        editor.openNewPost()
                        val a = requireNotNull(editor.state.value).editText("A").addImages(listOf(shared, unique))
                        editor.update(a)
                        editor.switchFromDraftBox(null)
                        val b = requireNotNull(editor.state.value).editText("B").addImages(listOf(shared))
                        editor.update(b)
                        editor.switchFromDraftBox(null)
                        editor.update(requireNotNull(editor.state.value).editText("C"))
                        editor.switchFromDraftBox(null)
                        val saved = repository.observeDrafts().first().associateBy { it.text }
                        editor.switchFromDraftBox(saved.getValue("B"))
                        val active = requireNotNull(editor.state.value)
                        assertEquals(1, editor.deleteSavedDrafts(setOf(a.effectiveDraftId, b.effectiveDraftId)))
                        assertTrue(editor.state.value === active)
                        assertArrayEquals(media.firstBytes, attachmentBytes(shared))
                        assertFalse(File(requireNotNull(unique.toUri().path)).exists())
                    }
                    withDatabase(app, trial) { database ->
                        val drafts = repository(server, database).observeDrafts().first()
                        assertEquals(setOf("B", "C"), drafts.map { it.text }.toSet())
                        val retained = drafts.single { it.text == "B" }
                        assertArrayEquals(media.firstBytes, attachmentBytes(retained.imageUris.single()))
                    }
                } finally {
                    app.deleteDatabase("weibo-$trial-v1.db")
                    clearAccountSharedDraftFiles(app, trial)
                }
            }
        }

    @Test
    fun `group intent survives reopen`() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val trial = requireNotNull(persistentFixtureScope(true, "c".repeat(32)))
            MockWebServer().use { server ->
                try {
                    val blocked =
                        withDatabase(app, trial) { database ->
                            val repository = repository(server, database)
                            val editor = DraftEditor(this, repository)
                            editor.openNewPost()
                            editor.update(requireNotNull(editor.state.value).editText("group draft"))
                            editor.switchFromDraftBox(null)
                            editor.switchFromDraftBox(repository.observeDrafts().first().single())
                            val pending = requireNotNull(editor.state.value).setVisibility(null)
                            editor.update(pending)
                            withTimeout(5_000) {
                                repository.observeDrafts().first { it.size == 1 && it.single().visibility == null }
                            }
                            val row =
                                database
                                    .drafts()
                                    .observeDrafts()
                                    .first()
                                    .single()
                            val options = Json.parseToJsonElement(requireNotNull(row.optionsJson)).jsonObject
                            assertEquals(JsonNull, options["visibility"])
                            pending
                        }
                    withDatabase(app, trial) { database ->
                        val repository = repository(server, database)
                        val editor = DraftEditor(this, repository)
                        val stored = repository.observeDrafts().first().single()
                        editor.openDraft(stored.id)
                        val restored = requireNotNull(editor.state.value)
                        assertEquals(blocked, restored)
                        assertFalse(restored.canSubmit)
                        assertFalse(publishDraft(app, repository, restored, restored.effectiveDraftId, false).success)
                        editor.submit { error("Unconfirmed group intent must not submit") }
                        assertEquals(0, server.requestCount)
                        editor.update(restored.setVisibility(PostVisibility.OnlyMe))
                        assertTrue(requireNotNull(editor.state.value).canSubmit)
                        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"id":"7001"}}"""))
                        editor.submit { sendDraft(app, repository, it, false) }
                        withTimeout(5_000) { editor.state.first { it == null } }
                        assertEquals(1, server.requestCount)
                        val published = request(server, "/ajax/statuses/update")
                        assertEquals(
                            """{"status":"group draft","pic_id":"","visible":"1"}""",
                            published.body.readUtf8(),
                        )
                    }
                } finally {
                    app.deleteDatabase("weibo-$trial-v1.db")
                }
            }
        }

    @Test
    fun `typing again cannot cancel the pending audience write`() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val trial = requireNotNull(persistentFixtureScope(true, "d".repeat(32)))
            MockWebServer().use { server ->
                try {
                    withDatabase(app, trial) { database ->
                        val repository = repository(server, database)
                        val pending = CompletableDeferred<Unit>()
                        val allowAudience = CompletableDeferred<Unit>()
                        val allowText = CompletableDeferred<Unit>()
                        val composer =
                            object : WeiboComposer by repository {
                                override suspend fun saveDraft(draft: DraftPost) {
                                    when {
                                        draft.visibility == null && draft.text == "first" -> {
                                            pending.complete(Unit)
                                            allowAudience.await()
                                        }
                                        draft.text == "next" -> allowText.await()
                                    }
                                    repository.saveDraft(draft)
                                }
                            }
                        val editor = DraftEditor(this, composer)
                        editor.openNewPost()
                        editor.update(requireNotNull(editor.state.value).editText("first"))
                        editor.switchFromDraftBox(null)
                        editor.switchFromDraftBox(repository.observeDrafts().first().single())
                        try {
                            editor.update(requireNotNull(editor.state.value).setVisibility(null))
                            withTimeout(5_000) { pending.await() }
                            editor.update(requireNotNull(editor.state.value).editText("next"))
                            allowAudience.complete(Unit)
                            val committed =
                                withTimeout(5_000) {
                                    repository.observeDrafts().first { it.single().visibility == null }.single()
                                }
                            assertEquals("first", committed.text)
                            allowText.complete(Unit)
                            val latest =
                                withTimeout(5_000) {
                                    repository.observeDrafts().first { it.single().text == "next" }.single()
                                }
                            assertNull(latest.visibility)
                            assertEquals(0, server.requestCount)
                        } finally {
                            allowAudience.complete(Unit)
                            allowText.complete(Unit)
                        }
                    }
                } finally {
                    app.deleteDatabase("weibo-$trial-v1.db")
                }
            }
        }

    @Test
    fun `stale public row awaits secure save`() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val trial = requireNotNull(persistentFixtureScope(true, "e".repeat(32)))
            val media = TestDraftMedia(app)
            MockWebServer().use { server ->
                try {
                    withDatabase(app, trial) { database ->
                        val repository = repository(server, database)
                        val started = CompletableDeferred<Unit>()
                        val release = CompletableDeferred<Unit>()
                        val composer =
                            object : WeiboComposer by repository {
                                override suspend fun saveDraft(draft: DraftPost) {
                                    if (draft.visibility == null) {
                                        started.complete(Unit)
                                        release.await()
                                    }
                                    repository.saveDraft(draft)
                                }
                            }
                        val editor = DraftEditor(this, composer)
                        editor.openNewPost()
                        val attachment = copyDraftImagesToAccount(app, trial, listOf(media.firstImage)).uris.single()
                        val hostAttachment = hostFileUri(attachment, media, trial)
                        val initial =
                            requireNotNull(editor.state.value)
                                .editText("retained draft")
                                .addImages(listOf(hostAttachment))
                        editor.update(initial)
                        editor.switchFromDraftBox(null)
                        val stale = repository.observeDrafts().first().single()
                        editor.switchFromDraftBox(stale)
                        try {
                            editor.update(requireNotNull(editor.state.value).setVisibility(null))
                            withTimeout(5_000) { started.await() }
                            val stillPublic = repository.observeDrafts().first().single()
                            assertEquals(PostVisibility.Public, stillPublic.visibility)
                            editor.close()
                            val reopening = launch(start = CoroutineStart.UNDISPATCHED) { editor.openDraft(stale.id) }
                            assertNull(editor.state.value)
                            editor.submit { error("No stale public editor may submit") }
                            assertEquals(0, server.requestCount)
                            release.complete(Unit)
                            withTimeout(5_000) { reopening.join() }
                            val current = requireNotNull(editor.state.value)
                            assertNull(current.visibility)
                            assertFalse(current.canSubmit)
                            assertEquals(stale.text, current.text)
                            assertEquals(stale.imageUris, current.imageUris)
                            assertArrayEquals(media.firstBytes, attachmentBytes(hostAttachment))
                            assertFalse(publishDraft(app, repository, current, current.effectiveDraftId, false).success)
                            assertEquals(0, server.requestCount)
                        } finally {
                            release.complete(Unit)
                        }
                    }
                } finally {
                    app.deleteDatabase("weibo-$trial-v1.db")
                    clearAccountSharedDraftFiles(app, trial)
                }
            }
        }

    private suspend fun saveBoth(
        editor: DraftEditor,
        media: TestDraftMedia,
        trial: String,
    ): Pair<ComposeUiState, ComposeUiState> {
        editor.openNewPost()
        val images = copyDraftImagesToAccount(media.app, trial, listOf(media.firstImage, media.secondImage))
        assertEquals(0, images.failedCount)
        val video = requireNotNull(copyDraftVideoToAccount(media.app, trial, media.video))
        val a =
            requireNotNull(editor.state.value)
                .editText("draft A [期待] #fixture#")
                .addImages(images.uris.map { hostFileUri(it, media, trial) })
                .moveImage(0, 1)
                .setVideo(hostFileUri(video.uri, media, trial), video.displayName)
                .setDeclaration(ContentDeclaration.AiGenerated)
                .setVisibility(PostVisibility.CloseFriends)
        editor.update(a)
        editor.switchFromDraftBox(null)
        val bImage = copyDraftImagesToAccount(media.app, trial, listOf(media.secondImage))
        assertEquals(0, bImage.failedCount)
        val b =
            requireNotNull(editor.state.value)
                .editText("draft B")
                .addImages(bImage.uris.map { hostFileUri(it, media, trial) })
                .setVisibility(PostVisibility.OnlyMe)
        editor.update(b)
        editor.switchFromDraftBox(null)
        return a to b
    }

    private suspend fun injectLegacyAudience(
        database: WeiboDatabase,
        state: ComposeUiState,
    ) {
        val row =
            database
                .drafts()
                .observeDrafts()
                .first()
                .single { it.id == state.effectiveDraftId }
        val original = Json.parseToJsonElement(requireNotNull(row.optionsJson)).jsonObject
        val unknown = Json.parseToJsonElement("""{"groupId":"fixture"}""")
        val input = JsonObject(original + ("visibility" to unknown)).toString()
        database.drafts().putDraft(row.copy(optionsJson = input))
        val stored =
            database
                .drafts()
                .observeDrafts()
                .first()
                .single { it.id == row.id }
        assertEquals(input, stored.optionsJson)
    }

    private suspend fun checkRecoveredAndPublish(
        trial: String,
        server: MockWebServer,
        database: WeiboDatabase,
        saved: Pair<ComposeUiState, ComposeUiState>,
        media: TestDraftMedia,
        scope: CoroutineScope,
    ) {
        val app = media.app
        val repository = repository(server, database)
        val drafts = repository.observeDrafts().first().associateBy { it.id }
        val editor = editor(app, trial, server, database, scope)
        editor.openDraft(drafts.getValue(saved.first.effectiveDraftId).id)
        val a = requireNotNull(editor.state.value)
        assertEquals(saved.first.copy(visibility = null), a)
        assertArrayEquals(media.secondBytes, attachmentBytes(a.imageUris[0]))
        assertArrayEquals(media.firstBytes, attachmentBytes(a.imageUris[1]))
        assertArrayEquals(media.videoBytes, attachmentBytes(requireNotNull(a.videoUri)))
        assertEquals("fixture-video.mp4", a.videoDisplayName)
        val legacyRow =
            database
                .drafts()
                .observeDrafts()
                .first()
                .single { it.id == a.effectiveDraftId }
        assertEquals(
            Json.parseToJsonElement("""{"groupId":"fixture"}"""),
            Json.parseToJsonElement(requireNotNull(legacyRow.optionsJson)).jsonObject["visibility"],
        )
        val confirmed = a.setVisibility(PostVisibility.OnlyMe)
        val clear = ContentDeclaration.Unselected
        val blockedStates =
            listOf(a, a.setVideo(null), a.setDeclaration(clear), a.setVideo(null).setDeclaration(clear)) +
                listOf(confirmed, confirmed.setVideo(null), confirmed.setDeclaration(clear))
        for (blocked in blockedStates) {
            assertFalse(blocked.canSubmit)
            assertFalse(publishDraft(app, repository, blocked, blocked.effectiveDraftId, false).success)
        }
        editor.submit { error("Unsupported draft must not submit") }
        assertEquals(0, server.requestCount)
        editor.switchFromDraftBox(drafts.getValue(saved.second.effectiveDraftId))
        val resaved =
            database
                .drafts()
                .observeDrafts()
                .first()
                .single { it.id == a.effectiveDraftId }
        assertEquals(JsonNull, Json.parseToJsonElement(requireNotNull(resaved.optionsJson)).jsonObject["visibility"])
        val b = requireNotNull(editor.state.value)
        assertEquals(saved.second, b)
        assertArrayEquals(media.secondBytes, attachmentBytes(b.imageUris.single()))
        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"pid":"fixture-b"}}"""))
        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"id":"7001"}}"""))
        editor.submit { sendDraft(app, repository, it, false) }
        withTimeout(5_000) { editor.state.first { it == null } }
        assertBRequests(server, media.secondBytes)
        val retained = repository.observeDrafts().first().single()
        editor.openDraft(retained.id)
        assertEquals(a, editor.state.value)
        assertTrue(a.attachmentUris.all { File(requireNotNull(it.toUri().path)).isFile })
        val publishedImage = b.imageUris.single().toUri()
        assertFalse(File(requireNotNull(publishedImage.path)).exists())
    }

    private fun assertBRequests(
        server: MockWebServer,
        original: ByteArray,
    ) {
        assertEquals(2, server.requestCount)
        assertUpload(server, original)
        val published = request(server, "/ajax/statuses/update")
        assertEquals("""{"status":"draft B","pic_id":"fixture-b","visible":"1"}""", published.body.readUtf8())
    }
}

private fun assertUpload(
    server: MockWebServer,
    original: ByteArray,
) {
    val upload = request(server, "/ajax/statuses/uploadPic")
    val boundary = requireNotNull(upload.getHeader("Content-Type")).substringAfter("boundary=")
    val separator = "\r\n\r\n".encodeUtf8()
    val body = upload.body
    val headerEnd = body.indexOf(separator)
    check(headerEnd >= 0)
    val headers = body.readUtf8(headerEnd)
    assertTrue(headers.contains("name=\"pic\""))
    assertTrue(headers.contains("Content-Type: image/jpeg"))
    body.skip(separator.size.toLong())
    assertArrayEquals(original, body.readByteArray(body.indexOf("\r\n--$boundary".encodeUtf8())))
}

private fun request(
    server: MockWebServer,
    path: String,
): RecordedRequest =
    requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).also {
        assertEquals("POST", it.method)
        assertEquals(path, it.path)
    }

// Android Uri.fromFile uses Unix paths; Robolectric on Windows encodes the drive path as authority.
private fun hostFileUri(
    raw: String,
    media: TestDraftMedia,
    trial: String,
): String {
    val uri = raw.toUri()
    assertEquals("file", uri.scheme)
    val path = requireNotNull(uri.path)
    if (path.isNotBlank()) return raw
    check(File.separatorChar == '\\')
    val file = File(requireNotNull(uri.authority)).canonicalFile
    val root = File(media.app.noBackupFilesDir, "shared_drafts/$trial").canonicalFile
    assertEquals(root, file.parentFile)
    assertTrue(file.isFile)
    return file.toURI().toString()
}

private fun attachmentBytes(uri: String): ByteArray {
    assertEquals("file", uri.toUri().scheme)
    val path = requireNotNull(uri.toUri().path)
    check(path.isNotBlank())
    return File(path).readBytes()
}

private suspend fun <T> withDatabase(
    app: Application,
    trial: String?,
    block: suspend (WeiboDatabase) -> T,
): T {
    val database = openLoopbackDatabase(app, true, trial)
    return try {
        block(database)
    } finally {
        database.close()
    }
}

private fun repository(
    server: MockWebServer,
    database: WeiboDatabase,
): WeiboRepository {
    val origin = server.url("/").toString().trimEnd('/')
    return WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), database, WeiboPayloads(origin))
}

private fun editor(
    app: Application,
    trial: String,
    server: MockWebServer,
    database: WeiboDatabase,
    scope: CoroutineScope,
) = DraftEditor(scope, repository(server, database)) { removed, remaining ->
    releaseUnusedAccountDraftFiles(app, trial, removed, remaining)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TwoImageTest {
    @Test
    fun `two restored images publish in edited order`() = verifyTwoImageSubmission(ImageSubmission.Success)

    @Test
    fun `second image rejection retains both drafts`() = verifyTwoImageSubmission(ImageSubmission.Rejected)

    @Test
    fun `empty second image exits sending`() = verifyTwoImageSubmission(ImageSubmission.Empty)

    private enum class ImageSubmission {
        Success,
        Rejected,
        Empty,
    }

    private fun verifyTwoImageSubmission(outcome: ImageSubmission) =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val trial = requireNotNull(persistentFixtureScope(true, "d".repeat(32)))
            val media = TestDraftMedia(app)
            assertFalse(media.firstBytes.contentEquals(media.secondBytes))
            MockWebServer().use { server ->
                try {
                    val saved =
                        withDatabase(app, trial) { database ->
                            saveTwoImageDrafts(editor(app, trial, server, database, this), media, trial)
                        }
                    media.closePickerAccess()
                    withDatabase(app, trial) { database ->
                        val editor = editor(app, trial, server, database, this)
                        submitTwoImages(outcome, saved, media, editor, server, database)
                    }
                    withDatabase(app, trial) { database ->
                        val repository = repository(server, database)
                        val reopened = editor(app, trial, server, database, this)
                        val expected = if (outcome == ImageSubmission.Success) listOf(saved.second) else saved.toList()
                        assertEquals(
                            expected.map { it.effectiveDraftId }.toSet(),
                            repository
                                .observeDrafts()
                                .first()
                                .map { it.id }
                                .toSet(),
                        )
                        for (draft in expected) {
                            reopened.openDraft(draft.effectiveDraftId)
                            assertEquals(draft, reopened.state.value)
                            assertArrayEquals(media.secondBytes, attachmentBytes(draft.imageUris.first()))
                            if (draft == saved.first) {
                                val expectedSecond =
                                    if (outcome == ImageSubmission.Empty) byteArrayOf() else media.firstBytes
                                assertArrayEquals(expectedSecond, attachmentBytes(draft.imageUris[1]))
                            }
                            reopened.close(persistDraft = false)
                        }
                    }
                } finally {
                    app.deleteDatabase("weibo-$trial-v1.db")
                    clearAccountSharedDraftFiles(app, trial)
                }
            }
        }

    private suspend fun saveTwoImageDrafts(
        editor: DraftEditor,
        media: TestDraftMedia,
        trial: String,
    ): Pair<ComposeUiState, ComposeUiState> {
        editor.openNewPost()
        val images = copyDraftImagesToAccount(media.app, trial, listOf(media.firstImage, media.secondImage))
        assertEquals(0, images.failedCount)
        val a =
            requireNotNull(editor.state.value)
                .editText("draft A two images")
                .addImages(images.uris.map { hostFileUri(it, media, trial) })
                .moveImage(0, 1)
                .setVisibility(PostVisibility.OnlyMe)
        editor.update(a)
        editor.switchFromDraftBox(null)
        val bImage = copyDraftImagesToAccount(media.app, trial, listOf(media.secondImage))
        assertEquals(0, bImage.failedCount)
        val b =
            requireNotNull(editor.state.value)
                .editText("draft B control")
                .addImages(bImage.uris.map { hostFileUri(it, media, trial) })
                .setVisibility(PostVisibility.CloseFriends)
        editor.update(b)
        editor.switchFromDraftBox(null)
        return a to b
    }

    private suspend fun submitTwoImages(
        outcome: ImageSubmission,
        saved: Pair<ComposeUiState, ComposeUiState>,
        media: TestDraftMedia,
        editor: DraftEditor,
        server: MockWebServer,
        database: WeiboDatabase,
    ) {
        val repository = repository(server, database)
        editor.openDraft(saved.first.effectiveDraftId)
        val restored = requireNotNull(editor.state.value)
        assertEquals(saved.first, restored)
        assertArrayEquals(media.secondBytes, attachmentBytes(restored.imageUris[0]))
        assertArrayEquals(media.firstBytes, attachmentBytes(restored.imageUris[1]))
        if (outcome == ImageSubmission.Empty) {
            assertFalse(restored.imageUris[1] in saved.second.attachmentUris)
            File(requireNotNull(restored.imageUris[1].toUri().path)).writeBytes(byteArrayOf())
        }
        enqueueTwoImageResponses(server, outcome)
        editor.submit { sendDraft(media.app, repository, it, false) }
        val result = withTimeout(5_000) { editor.state.first { it?.isSubmitting != true } }
        val count =
            when (outcome) {
                ImageSubmission.Success -> 3
                ImageSubmission.Rejected -> 2
                ImageSubmission.Empty -> 1
            }
        assertEquals(count, server.requestCount)
        assertUpload(server, media.secondBytes)
        if (outcome != ImageSubmission.Empty) assertUpload(server, media.firstBytes)
        if (outcome == ImageSubmission.Success) {
            assertNull(result)
            assertEquals(1, editor.publishedCount)
            val published = request(server, "/ajax/statuses/update")
            assertEquals(
                """{"status":"draft A two images","pic_id":"fixture-picture-2,fixture-picture-1","visible":"1"}""",
                published.body.readUtf8(),
            )
        } else {
            val retained = requireNotNull(result)
            assertTrue(retained.error.orEmpty().isNotBlank())
            assertEquals(restored, retained.asDraft())
            assertEquals(0, editor.publishedCount)
            assertTrue(retained.canSubmit)
            editor.switchFromDraftBox(null)
        }
    }

    private fun enqueueTwoImageResponses(
        server: MockWebServer,
        outcome: ImageSubmission,
    ) {
        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"pid":"fixture-picture-2"}}"""))
        when (outcome) {
            ImageSubmission.Success -> {
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"pid":"fixture-picture-1"}}"""))
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"id":"7001"}}"""))
            }
            ImageSubmission.Rejected -> server.enqueue(MockResponse().setBody("""{"ok":0,"msg":"fixture rejection"}"""))
            ImageSubmission.Empty -> Unit
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaImportPermissionTest {
    @Test
    fun deniedVideoMimeKeepsDraftAndAllowsAnotherPick() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val trial = requireNotNull(persistentFixtureScope(true, "e".repeat(32)))
            val media = TestDraftMedia(app)
            MockWebServer().use { server ->
                try {
                    withDatabase(app, trial) { database ->
                        val editor = editor(app, trial, server, database, this)
                        editor.openNewPost()
                        val existing = requireNotNull(copyDraftVideoToAccount(app, trial, media.video))
                        val a =
                            requireNotNull(editor.state.value).editText("draft A video").setVideo(
                                hostFileUri(existing.uri, media, trial),
                                existing.displayName,
                            )
                        editor.update(a)
                        editor.switchFromDraftBox(null)
                        val b = requireNotNull(editor.state.value).editText("draft B control")
                        editor.update(b)
                        editor.switchFromDraftBox(null)
                        editor.close(persistDraft = false)
                        editor.openDraft(a.effectiveDraftId)
                        assertEquals(a, editor.state.value)
                        assertNull(copyDraftVideoToAccount(app, trial, media.deniedVideo))
                        assertEquals(a, editor.state.value)
                        assertArrayEquals(media.videoBytes, attachmentBytes(requireNotNull(a.videoUri)))
                        val replacement = requireNotNull(copyDraftVideoToAccount(app, trial, media.replacementVideo))
                        val updated =
                            a.editText("draft A edited").setVideo(
                                hostFileUri(replacement.uri, media, trial),
                                replacement.displayName,
                            )
                        editor.update(updated)
                        editor.switchFromDraftBox(null)
                        editor.close(persistDraft = false)
                        editor.openDraft(b.effectiveDraftId)
                        assertEquals(b, editor.state.value)
                        editor.close(persistDraft = false)
                        editor.openDraft(a.effectiveDraftId)
                        assertEquals(updated, editor.state.value)
                        assertArrayEquals(
                            media.replacementVideoBytes,
                            attachmentBytes(requireNotNull(updated.videoUri)),
                        )
                        assertEquals(0, server.requestCount)
                    }
                } finally {
                    app.deleteDatabase("weibo-$trial-v1.db")
                    clearAccountSharedDraftFiles(app, trial)
                }
            }
        }

    @Test
    fun deniedImageMimeDoesNotAbortDraftBatch() {
        val app = RuntimeEnvironment.getApplication()
        val trial = requireNotNull(persistentFixtureScope(true, "c".repeat(32)))
        val media = TestDraftMedia(app)
        try {
            val original = ComposeUiState(text = "draft A images", visibility = PostVisibility.OnlyMe)
            val selected = listOf(media.firstImage, media.deniedImage, media.secondImage)
            val result = copyDraftImagesToAccount(app, trial, selected)
            assertEquals(1, result.failedCount)
            val updated = original.addImages(result.uris.map { hostFileUri(it, media, trial) })
            assertEquals(original.text, updated.text)
            assertEquals(original.visibility, updated.visibility)
            assertEquals(2, updated.imageUris.size)
            assertArrayEquals(media.firstBytes, attachmentBytes(updated.imageUris[0]))
            assertArrayEquals(media.secondBytes, attachmentBytes(updated.imageUris[1]))
        } finally {
            clearAccountSharedDraftFiles(app, trial)
        }
    }

    @Test
    fun deniedImageMimeDoesNotAbortExternalShareBatch() {
        val app = RuntimeEnvironment.getApplication()
        val media = TestDraftMedia(app)
        val shareId = "mime-permission-test"
        try {
            val result = stageSharedImages(app, shareId, listOf(media.firstImage, media.deniedImage, media.secondImage))
            assertEquals(1, result.failedCount)
            assertEquals(2, result.uris.size)
            val uris = result.uris.map { hostFileUri(it, media, "pending/$shareId") }
            assertArrayEquals(media.firstBytes, attachmentBytes(uris[0]))
            assertArrayEquals(media.secondBytes, attachmentBytes(uris[1]))
        } finally {
            deleteStagedShareDir(app, shareId)
        }
    }
}

internal class TestDraftMedia(
    val app: Application,
) {
    val firstImage = Uri.parse("content://fixture-draft-media/first.jpg")
    val secondImage = Uri.parse("content://fixture-draft-media/second.jpg")
    val video = Uri.parse("content://fixture-draft-media/fixture-video.mp4")
    val deniedVideo = Uri.parse("content://fixture-draft-media/denied.mp4")
    val deniedImage = Uri.parse("content://fixture-draft-media/denied.jpg")
    val replacementVideo = Uri.parse("content://fixture-draft-media/replacement.mp4")
    val firstBytes = asset("cover.jpg")
    val secondBytes = asset("portrait.jpg")
    val videoBytes = asset("pip-motion.mp4")
    val replacementVideoBytes = asset("a.mp4")
    private var pickerAccessible = true

    init {
        ShadowContentResolver.registerProviderInternal("fixture-draft-media", DraftMediaProvider())
        val resolver = Shadows.shadowOf(app.contentResolver)
        val files =
            listOf(
                firstImage to firstBytes,
                secondImage to secondBytes,
                video to videoBytes,
                replacementVideo to replacementVideoBytes,
            )
        for ((uri, bytes) in files) {
            resolver.registerInputStreamSupplier(uri) {
                check(pickerAccessible) { "Picker grant already ended" }
                bytes.inputStream()
            }
        }
    }

    fun closePickerAccess() {
        pickerAccessible = false
    }

    private fun asset(name: String): ByteArray = app.assets.open("sanitized/media/$name").use { it.readBytes() }
}

private class DraftMediaProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String {
        if (uri.lastPathSegment?.startsWith("denied.") == true) throw SecurityException("Fixture MIME access denied")
        return if (uri.path.orEmpty().endsWith(".mp4")) "video/mp4" else "image/jpeg"
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
