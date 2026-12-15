package com.weiboreopen.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RelationDeepBoundaryTest {
    @get:Rule
    val compose = createComposeRule()

    private val fixture = DeepRelationResponses()
    private lateinit var server: MockWebServer
    private lateinit var workspace: AppWorkspace
    private lateinit var parent: CoroutineScope
    private lateinit var owner: RelationListOwner

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        server = MockWebServer().apply { dispatcher = fixture }
        val origin = server.url("/").toString().trimEnd('/')
        parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = openLoopbackDatabase(app, true)
        val api = WeiboAjaxClient(origin, allowLoopback = true)
        val repository = WeiboRepository(api, database, WeiboPayloads(origin))
        val source = AppSource(api, database, repository, parent, "loopback-isolated", initialUid = "6005")
        workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
        val route = AppPage.Relations("6005", false)
        owner = RelationListOwner(workspace, route)
        workspace.relationLists[route] = owner
    }

    @After
    fun cleanup() {
        runBlocking { workspace.source.retire().join() }
        workspace.source.database.close()
        parent.cancel()
        server.close()
    }

    @Test
    fun unchangedDeepPageUsesExactlyOneRequest() {
        loadThirtyPages()
        val start = fixture.readPages.size
        loadPage()
        val reads = fixture.readPages.drop(start)
        assertEquals(fixture.remaining.toList(), ids())
        assertEquals(listOf(31), reads)
        println("unchanged next pages=$reads; members=${ids().size}")
    }

    @Test
    fun unfollowThenNextPageKeepsAllMembersWithBoundedReads() {
        loadThirtyPages()
        val beforeWrite = fixture.readPages.size
        compose.runOnUiThread { owner.toggleFollow("900001", false) }
        compose.waitUntil(5_000) { ids().firstOrNull() == "900002" }
        assertEquals(listOf("900001"), fixture.unfollows.toList())
        assertEquals(emptyList<Int>(), fixture.readPages.drop(beforeWrite))
        val beforePage = fixture.readPages.size
        loadPage()
        val reads = fixture.readPages.drop(beforePage)
        assertEquals(fixture.remaining.toList(), ids())
        assertEquals(null, compose.runOnUiThread { owner.nextPage })
        assertTrue("One next-page action read ${reads.size} pages: $reads", reads.size <= 2)
        assertEquals(listOf(30, 31), reads)
        println("after removal next pages=$reads; members=${ids().size}; writes=${fixture.unfollows.size}")
    }

    @Test
    fun failedBoundaryAppendKeepsRowsUntilExplicitRetry() {
        loadPage()
        removeFirst()
        val preserved = ids()
        fixture.rejectPage = 2
        val start = fixture.readPages.size
        loadPage()
        assertEquals(listOf(1, 2), fixture.readPages.drop(start))
        assertEquals(preserved, ids())
        assertEquals(2, owner.nextPage)
        assertEquals("暂时无法读取用户列表", owner.error)
        assertFalse(owner.refreshRequired)
        fixture.rejectPage = null
        loadPage()
        assertEquals(listOf(1, 2, 1, 2), fixture.readPages.drop(start))
        assertEquals(fixture.remaining.take(20), ids())
    }

    @Test
    fun mismatchingBoundaryOffersExplicitFirstPageRefreshAndKeepsReadableRows() {
        loadPage()
        removeFirst()
        val preserved = ids()
        fixture.remaining.remove("900005")
        val start = fixture.readPages.size
        loadPage()
        assertEquals(listOf(1), fixture.readPages.drop(start))
        assertEquals(preserved, ids())
        assertTrue(owner.refreshRequired)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) { RelationsPane("6005", false) {} }
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("刷新列表"))
        compose.onNodeWithText("列表已变化，请从第一页刷新后继续阅读。").assertExists()
        compose.onNodeWithText("加载更多").assertDoesNotExist()
        compose.onNodeWithText("刷新列表").performClick()
        compose.waitUntil(5_000) { !owner.loading && !owner.refreshRequired }
        assertEquals(listOf(1, 1), fixture.readPages.drop(start))
        assertEquals(fixture.remaining.take(10), ids())
        assertEquals(2, owner.nextPage)
    }

    @Test
    fun inFlightOldPageCannotOverwriteConfirmedRemoval() {
        loadPage()
        val gate = CountDownLatch(1)
        fixture.pausePage = 2
        fixture.resumeRead = gate
        compose.runOnUiThread { owner.loadNext() }
        try {
            compose.waitUntil(5_000) { fixture.blockedRead }
            // The original transport serializes requests. Deliver a confirmed mutation from
            // a separate client while the old read is held at the server.
            val origin = server.url("/").toString().trimEnd('/')
            val api = WeiboAjaxClient(origin, allowLoopback = true)
            val repository = WeiboRepository(api, workspace.source.database, WeiboPayloads(origin))
            assertTrue(runBlocking { repository.setFollow("900001", false).success })
            compose.runOnUiThread { workspace.confirmRelationFollow("900001", false) }
            assertEquals("900002", ids().first())
            assertEquals(listOf("900001"), fixture.unfollows.toList())
        } finally {
            gate.countDown()
        }
        compose.waitUntil(5_000) { !owner.loading }
        assertEquals(fixture.remaining.take(9), ids())
        assertEquals(2, owner.nextPage)
        fixture.pausePage = null
        val start = fixture.readPages.size
        loadPage()
        assertEquals(listOf(1, 2), fixture.readPages.drop(start))
        assertEquals(fixture.remaining.take(20), ids())
    }

    @Test
    fun lateFollowersPagePreservesConfirmedFollow() = latePageKeepsFollow(AppPage.Relations("6005", true))

    @Test
    fun lateOtherFriendsPagePreservesConfirmedFollow() = latePageKeepsFollow(AppPage.Relations("6006", false))

    private fun latePageKeepsFollow(route: AppPage.Relations) {
        val selected = "900001"
        val control = "900002"
        fixture.notFollowing.addAll(listOf(selected, control))
        compose.runOnUiThread {
            owner = RelationListOwner(workspace, route)
            workspace.relationLists[route] = owner
        }
        loadPage()
        assertEquals(false, owner.users.first { it.id == selected }.following)
        assertEquals(false, owner.users.first { it.id == control }.following)
        val gate = CountDownLatch(1)
        fixture.pausePage = 2
        fixture.resumeRead = gate
        compose.runOnUiThread { owner.loadNext() }
        try {
            compose.waitUntil(5_000) { fixture.blockedRead }
            val origin = server.url("/").toString().trimEnd('/')
            val api = WeiboAjaxClient(origin, allowLoopback = true)
            val repository = WeiboRepository(api, workspace.source.database, WeiboPayloads(origin))
            assertTrue(runBlocking { repository.setFollow(selected, true).success })
            compose.runOnUiThread { workspace.confirmRelationFollow(selected, true) }
            assertEquals(true, owner.users.first { it.id == selected }.following)
        } finally {
            gate.countDown()
        }
        compose.waitUntil(5_000) { !owner.loading }
        assertEquals(fixture.remaining.take(20), ids())
        assertEquals(true, owner.users.first { it.id == selected }.following)
        assertEquals(false, owner.users.first { it.id == control }.following)
        assertEquals(listOf(selected), fixture.follows.toList())
        assertEquals(emptyList<String>(), fixture.unfollows.toList())
        assertEquals(listOf(1, 2), fixture.readPages.toList())
        fixture.notFollowing.add(selected)
        compose.runOnUiThread { owner.refresh() }
        compose.waitUntil(5_000) { !owner.loading }
        assertEquals(fixture.remaining.take(10), ids())
        assertEquals(false, owner.users.first { it.id == selected }.following)
        assertEquals(false, owner.users.first { it.id == control }.following)
        assertEquals(listOf(1, 2, 1), fixture.readPages.toList())
        assertEquals(listOf(selected), fixture.follows.toList())
    }

    private fun removeFirst() {
        compose.runOnUiThread { owner.toggleFollow("900001", false) }
        compose.waitUntil(5_000) { ids().firstOrNull() == "900002" }
    }

    private fun loadThirtyPages() {
        for (page in 1..30) {
            val start = fixture.readPages.size
            loadPage()
            assertEquals((1..page * 10).map { (900000 + it).toString() }, ids())
            assertEquals(listOf(page), fixture.readPages.drop(start))
        }
    }

    private fun loadPage() {
        compose.runOnUiThread { owner.loadNext() }
        compose.waitUntil(5_000) { !owner.loading }
    }

    private fun ids() = owner.users.map { it.id }
}

private class DeepRelationResponses : Dispatcher() {
    val remaining = CopyOnWriteArrayList((900001..900310).map(Int::toString))
    val readPages = CopyOnWriteArrayList<Int>()
    val unfollows = CopyOnWriteArrayList<String>()
    val follows = CopyOnWriteArrayList<String>()
    val notFollowing = CopyOnWriteArrayList<String>()

    @Volatile
    var rejectPage: Int? = null

    @Volatile
    var pausePage: Int? = null

    @Volatile
    var resumeRead: CountDownLatch? = null

    @Volatile
    var blockedRead = false

    override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
        return when (url.encodedPath) {
            "/ajax/friendships/friends", "/ajax/friendships/followers" ->
                readPage(requireNotNull(url.queryParameter("page")).toInt())
            "/ajax/friendships/create" -> {
                val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                val id = body.getValue("friend_uid").jsonPrimitive.content
                follows += id
                notFollowing.remove(id)
                json("""{"ok":1,"data":{"user":${user(id)}}}""")
            }
            "/ajax/friendships/destroy" -> {
                val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                val id = body.getValue("friend_uid").jsonPrimitive.content
                unfollows += id
                if (remaining.remove(id)) {
                    json("""{"ok":1,"data":{"user":${user(id, false)}}}""")
                } else {
                    json("""{"ok":0}""")
                }
            }
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun readPage(page: Int): MockResponse {
        readPages += page
        if (page == rejectPage) return json("""{"ok":0}""")
        val rows = remaining.drop((page - 1) * 10).take(10)
        val payload = rows.joinToString(",") { user(it, it !in notFollowing) }
        val next = if (page * 10 < remaining.size) page + 1 else 0
        if (page == pausePage) {
            blockedRead = true
            requireNotNull(resumeRead).await(15, TimeUnit.SECONDS)
        }
        return json("""{"ok":1,"data":{"users":[$payload],"next_page":$next}}""")
    }

    private fun user(
        id: String,
        following: Boolean = true,
    ) = """{"id":$id,"screen_name":"Deep fixture $id","following":$following,"follow_me":false}"""

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
