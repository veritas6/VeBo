package com.weiboreopen.app

import android.app.Application
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.core.ContentDeclaration
import com.weiboreopen.core.DraftEntity
import com.weiboreopen.core.PostVisibility
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DeclarationDraftTest {
    @Test
    fun `damaged options require both confirmations without blocking other drafts`() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val name = "damaged-options.db"
            val bytes = app.assets.open("sanitized/media/cover.jpg").use { it.readBytes() }
            val image = File.createTempFile("damaged-", ".jpg", app.noBackupFilesDir).apply { writeBytes(bytes) }
            val uri = image.toURI().toString()
            MockWebServer().use { server ->
                try {
                    withRoom(app, name) { database ->
                        val dao = database.drafts()
                        dao.putDraft(DraftEntity("A", "Publish", null, null, "damaged draft", 1, "[]"))
                        dao.putDraft(
                            DraftEntity("B", "Publish", null, null, "normal draft", 2, """{"visibility":"OnlyMe"}"""),
                        )
                        dao.putDraft(DraftEntity("legacy", "Publish", null, null, "legacy draft", 3, null))
                        dao.putDraft(DraftEntity("literal", "Publish", null, null, "literal null", 4, "null"))
                        dao.putDraft(DraftEntity("broken", "Publish", null, null, "broken JSON", 5, "{"))
                    }
                    withRoom(app, name) { database ->
                        val repository = repository(server, database)
                        val editor = DraftEditor(this, repository)
                        assertDamagedDraft(app, server, repository, editor, uri)
                    }
                    withRoom(app, name) { database ->
                        val repository = repository(server, database)
                        val restored = repository.observeDrafts().first().single { it.id == "A" }
                        assertEquals("damaged draft", restored.text)
                        assertEquals(null, restored.visibility)
                        assertEquals(ContentDeclaration.NoLabel, restored.declaration)
                        assertEquals(listOf(uri), restored.imageUris)
                        assertArrayEquals(bytes, File(URI(restored.imageUris.single())).readBytes())
                        assertEquals(0, server.requestCount)
                    }
                } finally {
                    app.deleteDatabase(name)
                    image.delete()
                }
            }
        }

    private suspend fun assertDamagedDraft(
        app: Application,
        server: MockWebServer,
        repository: WeiboRepository,
        editor: DraftEditor,
        uri: String,
    ) {
        val drafts = repository.observeDrafts().first().associateBy { it.id }
        assertEquals(setOf("A", "B", "legacy", "literal", "broken"), drafts.keys)
        for (id in listOf("literal", "broken")) {
            val damaged = drafts.getValue(id)
            assertEquals(null, damaged.visibility)
            assertEquals(ContentDeclaration.Unrecognized, damaged.declaration)
        }
        editor.openDraft("A")
        val a = requireNotNull(editor.state.value)
        assertEquals("damaged draft", a.text)
        assertEquals("A", a.effectiveDraftId)
        assertEquals(null, a.visibility)
        assertEquals(ContentDeclaration.Unrecognized, a.declaration)
        val withImage = a.addImages(listOf(uri))
        editor.update(withImage)
        assertEquals(listOf(uri), requireNotNull(editor.state.value).imageUris)
        assertBlocked(app, server, repository, editor, withImage)
        editor.update(withImage.setVisibility(PostVisibility.OnlyMe))
        assertBlocked(app, server, repository, editor, requireNotNull(editor.state.value))
        editor.update(withImage.setDeclaration(ContentDeclaration.NoLabel))
        assertBlocked(app, server, repository, editor, requireNotNull(editor.state.value))
        editor.switchFromDraftBox(drafts.getValue("B"))
        assertEquals("normal draft", editor.state.value?.text)
        assertEquals(PostVisibility.OnlyMe, editor.state.value?.visibility)
        assertTrue(requireNotNull(editor.state.value).canSubmit)
        editor.switchFromDraftBox(drafts.getValue("legacy"))
        assertEquals(PostVisibility.Public, editor.state.value?.visibility)
        assertEquals(ContentDeclaration.Unselected, editor.state.value?.declaration)
        assertTrue(requireNotNull(editor.state.value).canSubmit)
        assertEquals(0, server.requestCount)
        editor.close(persistDraft = false)
    }

    @Test
    fun `unknown and legacy declarations survive disk reopen without cross draft changes`() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val name = "declarations.db"
            val bytes = app.assets.open("sanitized/media/cover.jpg").use { it.readBytes() }
            val image = File.createTempFile("declaration-", ".jpg", app.noBackupFilesDir)
            image.writeBytes(bytes)
            val uri = image.toURI().toString()
            MockWebServer().use { server ->
                try {
                    withRoom(app, name) { database -> seed(database, uri) }
                    withRoom(app, name) { database ->
                        val repository = repository(server, database)
                        val editor = DraftEditor(this, repository)
                        checkAndChangeUnknown(app, server, repository, editor, uri)
                    }
                    withRoom(app, name) { database ->
                        val repository = repository(server, database)
                        val editor = DraftEditor(this, repository)
                        checkRestoredAndPublish(app, server, repository, editor, uri)
                    }
                    assertArrayEquals(bytes, image.readBytes())
                } finally {
                    app.deleteDatabase(name)
                    image.delete()
                }
            }
        }

    private suspend fun seed(
        database: WeiboDatabase,
        uri: String,
    ) {
        val options =
            """{"images":[${JsonPrimitive(uri)}],"declaration":{"future":"keep"},"contentWarning":true}"""
        val dao = database.drafts()
        dao.putDraft(DraftEntity("A", "Publish", null, null, "unknown draft", 1, options))
        dao.putDraft(DraftEntity("B", "Publish", null, null, "normal draft", 2, """{"aiGenerated":false}"""))
        dao.putDraft(DraftEntity("C", "Publish", null, null, "legacy AI", 3, """{"aiGenerated":true}"""))
        dao.putDraft(DraftEntity("D", "Publish", null, null, "explicit none", 4, """{"declaration":"NoLabel"}"""))
    }

    private suspend fun checkAndChangeUnknown(
        app: Application,
        server: MockWebServer,
        repository: WeiboRepository,
        editor: DraftEditor,
        uri: String,
    ) {
        val ids = repository.observeDrafts().first().map { it.id }
        assertEquals(setOf("A", "B", "C", "D"), ids.toSet())
        editor.openDraft("A")
        val a = requireNotNull(editor.state.value)
        assertEquals("unknown draft", a.text)
        assertEquals(listOf(uri), a.imageUris)
        assertEquals(ContentDeclaration.Unrecognized, a.declaration)
        assertTrue(a.contentWarning)
        assertEquals("请重新选择内容声明后再发布。", a.unsupportedPublishReason)
        assertBlocked(app, server, repository, editor, a)
        editor.update(a.setDeclaration(ContentDeclaration.Reposted, true))
        editor.update(requireNotNull(editor.state.value).editText("edited draft A"))
        editor.switchFromDraftBox(repository.observeDrafts().first().single { it.id == "B" })
        assertEquals(ContentDeclaration.Unselected, editor.state.value?.declaration)
        assertEquals(false, editor.state.value?.contentWarning)
        assertTrue(requireNotNull(editor.state.value).canSubmit)
        editor.close(persistDraft = false)
    }

    private suspend fun checkRestoredAndPublish(
        app: Application,
        server: MockWebServer,
        repository: WeiboRepository,
        editor: DraftEditor,
        uri: String,
    ) {
        val drafts = repository.observeDrafts().first().associateBy { it.id }
        assertEquals("edited draft A", drafts.getValue("A").text)
        assertEquals(ContentDeclaration.Reposted, drafts.getValue("A").declaration)
        assertTrue(drafts.getValue("A").contentWarning)
        assertEquals(listOf(uri), drafts.getValue("A").imageUris)
        val expectedImage = app.assets.open("sanitized/media/cover.jpg").use { it.readBytes() }
        assertArrayEquals(expectedImage, File(URI(drafts.getValue("A").imageUris.single())).readBytes())
        assertEquals(ContentDeclaration.Unselected, drafts.getValue("B").declaration)
        assertEquals(ContentDeclaration.AiGenerated, drafts.getValue("C").declaration)
        assertEquals(ContentDeclaration.NoLabel, drafts.getValue("D").declaration)
        for (id in listOf("A", "C", "D")) {
            editor.openDraft(id)
            assertBlocked(app, server, repository, editor, requireNotNull(editor.state.value))
            editor.close(persistDraft = false)
        }
        editor.openDraft("B")
        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"id":"7001"}}"""))
        editor.submit { state ->
            if (publishDraft(app, repository, state, state.effectiveDraftId, false).success) null else "failed"
        }
        withTimeout(5_000) { editor.state.first { it == null } }
        assertEquals(1, server.requestCount)
        val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("POST", request.method)
        assertEquals("/ajax/statuses/update", request.path)
        val remaining = repository.observeDrafts().first().associateBy { it.id }
        assertEquals(drafts - "B", remaining)
    }

    private suspend fun assertBlocked(
        app: Application,
        server: MockWebServer,
        repository: WeiboRepository,
        editor: DraftEditor,
        state: ComposeUiState,
    ) {
        assertFalse(state.canSubmit)
        editor.submit { error("Blocked declaration must not reach submission") }
        assertFalse(publishDraft(app, repository, state, state.effectiveDraftId, false).success)
        assertEquals(0, server.requestCount)
        assertEquals(state, editor.state.value)
    }

    private fun repository(
        server: MockWebServer,
        database: WeiboDatabase,
    ): WeiboRepository {
        val origin = server.url("/").toString().trimEnd('/')
        return WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), database, WeiboPayloads(origin))
    }

    private suspend fun <T> CoroutineScope.withRoom(
        app: Application,
        name: String,
        block: suspend (WeiboDatabase) -> T,
    ): T {
        val database = WeiboDatabase.open(app, name)
        return try {
            block(database)
        } finally {
            database.close()
        }
    }
}
