package com.weiboreopen.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.withTransaction
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DraftDeletePageTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun localListsDoNotRenderEmptyUntilTheFirstEmission() {
        val rows = MutableSharedFlow<List<String>>(replay = 1)
        compose.setContent {
            MaterialTheme {
                LocalListContent(rows, "草稿箱", {}) { Text(it.singleOrNull() ?: "空列表") }
            }
        }
        compose.onNodeWithText("空列表").assertDoesNotExist()
        compose.onNodeWithContentDescription("正在读取草稿箱").assertExists()
        compose.runOnIdle { assertTrue(rows.tryEmit(listOf("已保存"))) }
        compose.onNodeWithText("已保存").assertExists()
        compose.runOnIdle { assertTrue(rows.tryEmit(emptyList())) }
        compose.onNodeWithText("空列表").assertExists()
    }

    @Test
    fun leavingPageDoesNotCancelConfirmedClear() {
        val app = RuntimeEnvironment.getApplication()
        val trial = requireNotNull(persistentFixtureScope(true, "2".repeat(32)))
        val storage = File(app.noBackupFilesDir, "shared_drafts/$trial").apply { mkdirs() }
        val unique = File(storage, "unique.jpg").apply { writeText("unique fixture") }
        val shared = File(storage, "shared.jpg").apply { writeText("shared fixture") }
        val drafts =
            listOf(
                DraftPost("A", DraftMode.Publish, text = "delete A", imageUris = listOf(unique.toURI().toString())),
                DraftPost("B", DraftMode.Publish, text = "delete B", imageUris = listOf(shared.toURI().toString())),
            )
        val later = DraftPost("C", DraftMode.Publish, text = "retain C", imageUris = listOf(shared.toURI().toString()))
        val parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        MockWebServer().use { server ->
            val database = openLoopbackDatabase(app, true, trial)
            val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
            val repository = WeiboRepository(api, database)
            val source =
                AppSource(api, database, repository, parent, trial) { removed, remaining ->
                    releaseUnusedAccountDraftFiles(app, trial, removed, remaining)
                }
            val release = CompletableDeferred<Unit>()
            try {
                runBlocking {
                    drafts.forEach { repository.saveDraft(it) }
                    source.editor.openDraft("A")
                }
                assertEquals("A", requireNotNull(source.editor.state.value).effectiveDraftId)
                showDraftPage(AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {})
                val held = CompletableDeferred<Unit>()
                val blocker =
                    parent.launch(Dispatchers.IO) {
                        database.withTransaction {
                            held.complete(Unit)
                            release.await()
                            repository.saveDraft(later)
                        }
                    }
                runBlocking { withTimeout(5_000) { held.await() } }
                confirmClearAndLeave(source.editor)
                release.complete(Unit)
                runBlocking { withTimeout(5_000) { blocker.join() } }
                awaitDeletion(repository, unique, shared)
                runBlocking { source.retire().join() }
                database.close()
                assertReopened(app, trial, api, later, shared)
            } finally {
                release.complete(Unit)
                parent.cancel()
                database.close()
                app.deleteDatabase("weibo-$trial-v1.db")
                clearAccountSharedDraftFiles(app, trial)
            }
        }
    }

    private fun awaitDeletion(
        repository: WeiboRepository,
        unique: File,
        shared: File,
    ) {
        compose.waitUntil(timeoutMillis = 5_000) {
            runBlocking {
                val ids =
                    repository
                        .observeDrafts()
                        .first()
                        .map { it.id }
                        .toSet()
                ids == setOf("C") && !unique.exists()
            }
        }
        assertFalse(unique.exists())
        assertTrue(shared.isFile)
    }

    private fun showDraftPage(workspace: AppWorkspace) {
        var opened by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    if (opened) DraftBoxPane(back = { opened = false })
                }
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("delete A").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("delete A").assertExists()
        compose.onNodeWithText("delete B").assertExists()
    }

    private fun confirmClearAndLeave(editor: DraftEditor) {
        compose.runOnIdle {
            editor.update(requireNotNull(editor.state.value).editText("late A"))
            editor.close()
        }
        compose.onNodeWithContentDescription("清空").performClick()
        compose.onNodeWithText("清空").performClick()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("草稿箱").assertDoesNotExist()
    }

    private fun assertReopened(
        app: android.app.Application,
        trial: String,
        api: WeiboAjaxClient,
        expected: DraftPost,
        shared: File,
    ) {
        val reopened = openLoopbackDatabase(app, true, trial)
        try {
            runBlocking {
                val remaining = WeiboRepository(api, reopened).observeDrafts().first().single()
                assertEquals(expected.id, remaining.id)
                assertEquals(expected.imageUris, remaining.imageUris)
                assertEquals("shared fixture", shared.readText())
            }
        } finally {
            reopened.close()
        }
    }
}
