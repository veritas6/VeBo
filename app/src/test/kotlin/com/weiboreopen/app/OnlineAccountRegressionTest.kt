package com.weiboreopen.app

import android.content.Intent
import androidx.compose.material3.SnackbarHostState
import com.weiboreopen.app.media.OverlayPlayback
import com.weiboreopen.app.ui.components.StatusAction
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.core.DESKTOP_USER_AGENT
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.FeedEntryEntity
import com.weiboreopen.core.FeedGapEntity
import com.weiboreopen.core.ReadAnchorEntity
import com.weiboreopen.core.SingleExoPlayerManager
import com.weiboreopen.core.StatusEntity
import com.weiboreopen.core.WRITE_RESULT_UNCONFIRMED
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboWriteResult
import com.weiboreopen.core.accountDatabaseName
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class OnlineAccountRegressionTest {
    private val application = RuntimeEnvironment.getApplication()
    private val room = WeiboDatabase.open(application, DATABASE)

    @After
    fun closeRoom() {
        room.close()
        application.deleteDatabase(DATABASE)
    }

    @Test
    fun `old video close action cannot dismiss replacement and orphaned source cannot be claimed`() =
        runBlocking {
            MockWebServer().use { server ->
                val source = source(server, this)
                val model = WeiboAppViewModel(application)
                val post = requireNotNull(WeiboPayloads().status(Json.parseToJsonElement("""{"id":42}""")))
                val route = MediaPage.Videos(post, 0)
                val first = VideoSession(model, source, route, SnackbarHostState()) {}
                val second = VideoSession(model, source, route, SnackbarHostState()) {}
                val manager =
                    SingleExoPlayerManager(application, server.url("/").toString().trimEnd('/')) { "test" }
                val oldPlayback = OverlayPlayback(manager)
                val newPlayback = OverlayPlayback(manager)
                try {
                    VideoSessions.replace(first)
                    assertNull(VideoSessions.claim(first.ticket)) // The model does not own this source.
                    oldPlayback.play(server.url("/first.mp4").toString())
                    first.close = oldPlayback::close
                    VideoSessions.replace(second)
                    assertFalse(manager.hasActiveMedia)
                    newPlayback.play(server.url("/second.mp4").toString())
                    second.close = newPlayback::close
                    val active = manager.player.currentMediaItem
                    val receiver = VideoCloseReceiver()
                    receiver.onReceive(application, Intent().putExtra("video_ticket", first.ticket))
                    assertEquals(active, manager.player.currentMediaItem)
                    assertTrue(manager.player.playWhenReady)
                    receiver.onReceive(application, Intent().putExtra("video_ticket", second.ticket))
                    assertFalse(manager.hasActiveMedia)
                    assertNull(manager.player.currentMediaItem)
                } finally {
                    VideoSessions.closeFor(model)
                    manager.release()
                    source.retire().join()
                }
            }
        }

    @Test
    fun `logout retires writes and clears cache`() =
        runBlocking {
            MockWebServer().use { server ->
                val first = source(server, this)
                seedOldAccount(first.repository)
                first.editor.open(ComposeMode.NewPost)
                assertEquals(
                    "甲账号的草稿",
                    first.editor.state
                        .first { it != null }
                        ?.text,
                )
                val oldWrite = first.scope.launch { awaitCancellation() }

                first.retire().join()
                val signedOut = M0State(online = true, hasFixtures = true, loggedIn = true).withoutSession(busy = true)
                assertFalse(signedOut.canReadTimeline)
                assertTrue(oldWrite.isCancelled)
                assertNull(first.editor.state.value)
                room.clearAccountCache()
                assertAccountCacheEmpty(first.repository)

                val second = source(server, this)
                second.editor.open(ComposeMode.NewPost)
                assertTrue(requireNotNull(second.editor.state.first { it != null }).text.isEmpty())
                assertAccountCacheEmpty(second.repository)
                second.retire().join()
            }
        }

    @Test
    fun `editor preserves draft across recreate`() =
        runBlocking {
            MockWebServer().use { server ->
                val source = source(server, this)
                val editor = source.editor
                editor.open(ComposeMode.NewPost)
                val empty = requireNotNull(editor.state.first { it != null })
                val photo = "content://synthetic/photos/1"
                editor.update(empty.editText("跨重建的合成草稿").addImages(listOf(photo)))
                val recreatedEditor = source.editor.state.first()
                assertEquals("跨重建的合成草稿", recreatedEditor?.text)
                assertEquals(listOf(photo), recreatedEditor?.imageUris)
                withTimeout(5_000) { source.repository.observeDrafts().first { it.isNotEmpty() } }
                val current = requireNotNull(editor.state.value)
                editor.update(current.editText("").removeImage(photo))
                withTimeout(5_000) { source.repository.observeDrafts().first { it.isEmpty() } }
                editor.close()
                editor.open(ComposeMode.NewPost)
                assertFalse(requireNotNull(editor.state.first { it != null }).hasDraft)
                source.retire().join()
            }
        }

    @Test
    fun `linked option persists and clears in Room`() =
        runBlocking {
            MockWebServer().use { server ->
                val source = source(server, this)
                val editor = source.editor
                val mode = ComposeMode.Comment("42", "合成微博")
                editor.open(mode)
                editor.update(requireNotNull(editor.state.first { it != null }).setAlsoRepost(true))
                editor.close()
                editor.open(mode)
                val reopened = requireNotNull(editor.state.first { it != null })
                assertTrue(reopened.alsoRepost)
                editor.update(reopened.setAlsoRepost(false))
                editor.close()
                editor.open(mode)
                assertFalse(requireNotNull(editor.state.first { it != null }).alsoRepost)
                assertTrue(
                    source.repository
                        .observeDrafts()
                        .first()
                        .isEmpty(),
                )
                source.retire().join()
            }
        }

    @Test
    fun `writes delete draft only when confirmed`() =
        runBlocking {
            MockWebServer().use { server ->
                val source = source(server, this)
                val composer = source.repository
                val writes: List<suspend () -> WeiboWriteResult> =
                    listOf(
                        { composer.publishStatus("合成发博") },
                        { composer.createComment("42", "合成评论") },
                        { composer.replyComment("42", "43", "合成回复") },
                        { composer.repost("42", "合成转发") },
                    )
                for (write in writes) {
                    server.enqueue(MockResponse().setBody("""{"error_code":10014}"""))
                    assertFalse(write().success)
                    val draft = composer.observeDrafts().first().single()
                    server.enqueue(MockResponse().setBody("{}"))
                    assertEquals(WRITE_RESULT_UNCONFIRMED, write().reason)
                    assertEquals(
                        draft.id,
                        composer
                            .observeDrafts()
                            .first()
                            .single()
                            .id,
                    )
                    server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"id":"47"}}"""))
                    assertEquals("47", write().id)
                    assertTrue(composer.observeDrafts().first().isEmpty())
                }
                source.retire().join()
            }
        }

    @Test
    fun `detail syncs optimistic actions and rollback`() =
        runBlocking {
            MockWebServer().use { server ->
                val source = source(server, this)
                val workspace =
                    AppWorkspace(source, WeiboAppViewModel(application), SnackbarHostState(), application) {}
                val payload = Json.parseToJsonElement("""{"id":42,"attitudes_count":4,"liked":false}""")
                val post = requireNotNull(WeiboPayloads().status(payload))
                val actions = workspace.cardActions(post)
                val failed =
                    MockResponse()
                        .setBody(
                            """{"ok":0}""",
                        ).setBodyDelay(350, java.util.concurrent.TimeUnit.MILLISECONDS)
                server.enqueue(failed)
                server.enqueue(MockResponse().setBody("""{"ok":1}"""))
                actions.onEngagement(post.id, StatusAction.Like)
                actions.onEngagement(post.id, StatusAction.Favorite)
                val optimistic =
                    withTimeout(5_000) {
                        while (workspace.localChanges[post.id]?.details?.favorited != true) delay(5)
                        requireNotNull(workspace.localChanges[post.id]).cardEngagement()
                    }
                assertTrue(optimistic.liked)
                assertTrue(optimistic.favorited)
                assertEquals(5L, optimistic.likes)
                val rollback =
                    withTimeout(5_000) {
                        while (workspace.localChanges[post.id]?.details?.liked == true) delay(5)
                        requireNotNull(workspace.localChanges[post.id]).cardEngagement()
                    }
                assertFalse(rollback.liked)
                assertTrue(rollback.favorited)
                assertEquals(4L, rollback.likes)
                source.retire().join()
            }
        }

    @Test
    fun `group list comes from current source only and failure is not an empty success`() =
        runBlocking {
            MockWebServer().use { server ->
                val sources =
                    listOf("loopback", "synthetic-account-a", "synthetic-account-b").map { account ->
                        val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                        AppSource(api, room, WeiboRepository(api, room), this, accountScope = account)
                    }
                try {
                    val workspaces =
                        sources.map { source ->
                            AppWorkspace(source, WeiboAppViewModel(application), SnackbarHostState(), application) {}
                        }
                    for ((index, workspace) in workspaces.withIndex()) {
                        val id = (501 + index).toString()
                        server.enqueue(
                            MockResponse().setBody(
                                """{"ok":1,"data":{"groups":[{"gid":"$id","title":"本人分组","type":20},
                                {"gid":"888","title":"非好友频道","type":8888}]}}""",
                            ),
                        )
                        workspace.loadGroups()
                        assertEquals(listOf(id), workspace.groups.map { it.id })
                        assertEquals(workspace.groups, workspace.managementGroups)
                    }
                    val current = workspaces.last()
                    server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"groups":[]}}"""))
                    current.refreshGroups()
                    assertTrue(current.groups.isEmpty())
                    assertTrue(current.managementGroups.isEmpty())
                    assertNull(current.groupError)
                    server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"unexpected":[]}}"""))
                    current.refreshGroups()
                    assertTrue(current.groups.isEmpty())
                    assertTrue(current.groupError != null)
                    assertEquals(listOf("501"), workspaces.first().groups.map { it.id })
                } finally {
                    sources.forEach { it.retire().join() }
                }
            }
        }

    @Test
    fun `group mutations require independently confirmed current permissions`() =
        runBlocking {
            MockWebServer().use { server ->
                val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                val repository = WeiboRepository(api, room, WeiboPayloads(server.url("/").toString()))
                val source = AppSource(api, room, repository, this, accountScope = "loopback")
                try {
                    val app = AppWorkspace(source, WeiboAppViewModel(application), SnackbarHostState(), application) {}
                    server.enqueue(
                        MockResponse().setBody(
                            """{"ok":1,"data":{"groups":[
                            {"gid":"501","title":"可改名","type":20,"fixture_can_rename":true,"fixture_can_delete":false},
                            {"gid":"502","title":"只读","type":20,"fixture_can_rename":false,"fixture_can_delete":false},
                            {"gid":"503","title":"未确认","type":20},
                            {"gid":"504","title":"可删除","type":20,"fixture_can_delete":true}]}}""",
                        ),
                    )
                    app.loadGroups()
                    assertEquals(4, app.managementGroups.size)
                    assertFalse(app.deletePermittedGroup("501"))
                    assertFalse(app.renamePermittedGroup("502", "新名称"))
                    assertFalse(app.deletePermittedGroup("503"))
                    assertFalse(app.renamePermittedGroup("504", "新名称"))
                    assertEquals(1, server.requestCount)
                    server.enqueue(MockResponse().setBody("""{"ok":0,"msg":"synthetic refusal"}"""))
                    assertFalse(app.renamePermittedGroup("501", "新名称"))
                    assertEquals("可改名", app.managementGroups.first { it.id == "501" }.name)
                    server.enqueue(MockResponse().setBody("""{"ok":1,"data":{}}"""))
                    assertTrue(app.deletePermittedGroup("504"))
                    assertEquals(3, server.requestCount)
                } finally {
                    source.retire().join()
                }
            }
        }

    @Test
    fun `group create receipt survives refresh and account switch without granting permissions`() =
        runBlocking {
            MockWebServer().use { server ->
                val sources =
                    listOf("synthetic-creation-a", "synthetic-creation-b").map { account ->
                        val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                        AppSource(api, room, WeiboRepository(api, room), this, accountScope = account)
                    }

                fun workspace(index: Int) =
                    AppWorkspace(sources[index], WeiboAppViewModel(application), SnackbarHostState(), application) {}
                val group = """{"gid":"701","title":"合成新分组","type":20}"""
                val list = """{"ok":1,"data":{"groups":[$group]}}"""
                try {
                    val first = workspace(0)
                    server.enqueue(MockResponse().setBody("""{"ok":0,"msg":"synthetic refusal"}"""))
                    assertFalse(first.createConfirmedGroup("未创建"))
                    assertTrue(first.confirmedCreatedGroupIds.isEmpty())
                    server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"group":$group}}"""))
                    assertTrue(first.createConfirmedGroup("合成新分组"))
                    server.enqueue(MockResponse().setBody(list))
                    first.refreshGroups()
                    assertEquals(setOf("701"), first.confirmedCreatedGroupIds)
                    assertEquals(listOf("701"), first.managementGroups.map { it.id })
                    assertEquals(first.groups, first.managementGroups)
                    assertFalse(first.renamePermittedGroup("701", "不允许改名"))
                    assertFalse(first.deletePermittedGroup("701"))
                    assertEquals(3, server.requestCount)
                    val second = workspace(1)
                    server.enqueue(MockResponse().setBody(list))
                    second.refreshGroups()
                    assertEquals(listOf("701"), second.managementGroups.map { it.id })
                    assertTrue(second.confirmedCreatedGroupIds.isEmpty())
                    val firstReloaded = workspace(0)
                    server.enqueue(MockResponse().setBody(list))
                    firstReloaded.refreshGroups()
                    assertEquals(setOf("701"), firstReloaded.confirmedCreatedGroupIds)
                    assertFalse(firstReloaded.deletePermittedGroup("701"))
                    assertEquals(5, server.requestCount)
                } finally {
                    sources.forEach {
                        GroupCreationStore(application, it.accountScope).clear()
                        it.retire().join()
                    }
                }
            }
        }

    @Test
    fun `signout clears creation receipts before another account reuses primary slot`() =
        runBlocking {
            MockWebServer().use { server ->
                val primaryScope = accountDatabaseName("primary").removeSuffix(".db")
                val otherScope = accountDatabaseName("synthetic-other").removeSuffix(".db")
                val group = """{"gid":"701","title":"合成分组","type":20}"""
                val groups = """{"ok":1,"data":{"groups":[$group]}}"""

                fun workspace(scope: String): AppWorkspace {
                    val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                    val source = AppSource(api, room, WeiboRepository(api, room), this, accountScope = scope)
                    return AppWorkspace(source, WeiboAppViewModel(application), SnackbarHostState(), application) {}
                }
                val first = workspace(primaryScope)
                val other = workspace(otherScope)
                try {
                    for (app in listOf(first, other)) {
                        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"group":$group}}"""))
                        assertTrue(app.createConfirmedGroup("合成分组"))
                        server.enqueue(MockResponse().setBody(groups))
                        app.refreshGroups()
                        assertEquals(setOf("701"), app.confirmedCreatedGroupIds)
                        app.source.retire().join()
                    }
                    clearSignedOutAccountData(application)
                    assertTrue(GroupCreationStore(application, otherScope).load().isEmpty())
                    val second = workspace(accountDatabaseName(null).removeSuffix(".db"))
                    try {
                        server.enqueue(MockResponse().setBody(groups))
                        second.refreshGroups()
                        assertEquals(listOf("701"), second.managementGroups.map { it.id })
                        assertTrue(second.confirmedCreatedGroupIds.isEmpty())
                        assertFalse(second.renamePermittedGroup("701", "不允许"))
                        assertFalse(second.deletePermittedGroup("701"))
                        assertEquals(5, server.requestCount)
                    } finally {
                        second.source.retire().join()
                    }
                } finally {
                    first.source.retire().join()
                    other.source.retire().join()
                    GroupCreationStore.clearAll(application)
                }
            }
        }

    @Test
    fun `player stop and release clear media state`() {
        val manager = SingleExoPlayerManager(application, "http://127.0.0.1:1") { DESKTOP_USER_AGENT }
        manager.play(listOf("http://127.0.0.1:1/a.mp4"), clip = 0) { listOf("http://127.0.0.1:1/b.mp4") }
        assertTrue(manager.hasActiveMedia)
        assertEquals(1, manager.player.mediaItemCount)
        manager.stop()
        assertFalse(manager.hasActiveMedia)
        assertEquals(0, manager.player.mediaItemCount)
        manager.play(listOf("http://127.0.0.1:1/a.mp4"), clip = 0) { listOf("http://127.0.0.1:1/b.mp4") }
        assertEquals(1, manager.player.mediaItemCount)
        manager.release()
        assertFalse(manager.hasActiveMedia)
        assertEquals(0, manager.player.mediaItemCount)
    }

    private fun source(
        server: MockWebServer,
        scope: CoroutineScope,
    ): AppSource {
        val api = WeiboAjaxClient("http://127.0.0.1:${server.port}", allowLoopback = true)
        return AppSource(api, room, WeiboRepository(api, room), scope)
    }

    private suspend fun seedOldAccount(repository: WeiboRepository) {
        val dao = room.feed()
        dao.putStatuses(listOf(StatusEntity("42", "甲账号的内容", null)))
        dao.putEntries(listOf(FeedEntryEntity(HOME_FEED, "42", 42)))
        dao.putGap(FeedGapEntity(HOME_FEED, "42", "40"))
        dao.putAnchor(ReadAnchorEntity(HOME_FEED, "42", 0))
        repository.saveDraft(DraftPost("publish", DraftMode.Publish, text = "甲账号的草稿"))
        repository.putMuteRule(MuteRule("mute-1", MuteRuleType.USER_ID, "10001", enabled = true, createdAtMs = 1L))
    }

    private suspend fun assertAccountCacheEmpty(repository: WeiboRepository) {
        val dao = room.feed()
        assertTrue(dao.readFeed(HOME_FEED).isEmpty())
        assertTrue(dao.readGaps(HOME_FEED).isEmpty())
        assertNull(dao.readAnchor(HOME_FEED))
        assertNull(room.timelineRows().readStatus("42"))
        assertTrue(
            room
                .timelineRows()
                .observeEntries(HOME_FEED)
                .first()
                .isEmpty(),
        )
        assertTrue(repository.observeDrafts().first().isEmpty())
        assertTrue(repository.observeMuteRules().first().isEmpty())
    }

    private companion object {
        const val DATABASE = "weibo-online.db"
    }
}
