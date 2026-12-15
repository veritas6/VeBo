package com.weiboreopen.app

import android.app.Application
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.core.ContentDeclaration
import com.weiboreopen.core.DraftEntity
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.URI

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DamagedAttachmentRecoveryTest {
    @Test
    fun `damaged option preserves existing attachments through save and disk reopen`() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val name = "damaged-media.db"
            val assets = listOf("cover.jpg", "avatar.jpg", "live-motion.mp4")
            val files = assets.map { asset -> localAsset(app, asset) }
            val originalBytes = files.map(File::readBytes)
            val uris = files.map { it.toURI().toString() }
            MockWebServer().use { server ->
                try {
                    withRoom(app, name) { database -> seed(database, uris) }
                    withRoom(app, name) { database ->
                        val repository = repository(server, database)
                        val editor = DraftEditor(this, repository)
                        editor.openDraft("A")
                        val state = requireNotNull(editor.state.value)
                        assertRecovered(state, "original text", uris, originalBytes)
                        editor.update(state.editText("edited text"))
                        editor.switchFromDraftBox(null)
                        assertEquals(0, server.requestCount)
                    }
                    withRoom(app, name) { database ->
                        val repository = repository(server, database)
                        val editor = DraftEditor(this, repository)
                        editor.openDraft("A")
                        val state = requireNotNull(editor.state.value)
                        assertRecovered(state, "edited text", uris, originalBytes)
                        editor.submit { error("Damaged options must not reach submission") }
                        assertFalse(publishDraft(app, repository, state, state.effectiveDraftId, false).success)
                        assertEquals(0, server.requestCount)
                        val drafts = repository.observeDrafts().first().associateBy { it.id }
                        assertEquals(setOf("A", "B"), drafts.keys)
                        assertEquals("normal draft", drafts.getValue("B").text)
                    }
                } finally {
                    app.deleteDatabase(name)
                    files.forEach { it.delete() }
                }
            }
        }

    private suspend fun seed(
        database: WeiboDatabase,
        uris: List<String>,
    ) {
        val images = uris.take(2).joinToString(",") { JsonPrimitive(it).toString() }
        val video = JsonPrimitive(uris.last())
        val options = """{"images":[$images],"videoUri":$video,"videoDisplayName":"original.mp4","repost":{}}"""
        database.drafts().putDraft(DraftEntity("A", "Publish", null, null, "original text", 1, options))
        database.drafts().putDraft(DraftEntity("B", "Publish", null, null, "normal draft", 2))
    }

    private fun assertRecovered(
        state: ComposeUiState,
        text: String,
        uris: List<String>,
        originalBytes: List<ByteArray>,
    ) {
        assertEquals("A", state.effectiveDraftId)
        assertEquals(text, state.text)
        assertEquals(null, state.visibility)
        assertEquals(ContentDeclaration.Unrecognized, state.declaration)
        assertFalse(state.canSubmit)
        assertEquals(uris.take(2), state.imageUris)
        assertEquals(uris.last(), state.videoUri)
        assertEquals("original.mp4", state.videoDisplayName)
        for ((uri, bytes) in (state.imageUris + requireNotNull(state.videoUri)).zip(originalBytes)) {
            assertArrayEquals(bytes, File(URI(uri)).readBytes())
        }
    }

    private fun localAsset(
        app: Application,
        name: String,
    ): File =
        File.createTempFile("draft-media-", ".${name.substringAfterLast('.')}", app.noBackupFilesDir).apply {
            app.assets.open("sanitized/media/$name").use { input -> outputStream().use { input.copyTo(it) } }
        }

    private fun repository(
        server: MockWebServer,
        database: WeiboDatabase,
    ): WeiboRepository {
        val origin = server.url("/").toString().trimEnd('/')
        return WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), database, WeiboPayloads(origin))
    }

    private suspend fun <T> withRoom(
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
