package com.weiboreopen.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.weiboreopen.core.LoopbackFixtureServer
import com.weiboreopen.core.UserPage
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RelationPositionTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var workspace: AppWorkspace
    private lateinit var server: LoopbackFixtureServer
    private lateinit var parent: CoroutineScope
    private val page = mutableStateOf<AppPage?>(null)

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        server = LoopbackFixtureServer(app.assets).apply { configureProfileRelations(true) }
        parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = openLoopbackDatabase(app, true)
        val api = WeiboAjaxClient(server.origin, allowLoopback = true)
        val repository = WeiboRepository(api, database, WeiboPayloads(server.origin))
        val source = AppSource(api, database, repository, parent, "loopback-isolated", initialUid = "6005")
        workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) { page.value = it }
    }

    @After
    fun cleanup() {
        runBlocking { workspace.source.retire().join() }
        workspace.source.database.close()
        parent.cancel()
        server.close()
    }

    @Test
    fun followingReturnsToSecondPageAtSamePosition() = verifyReturn(followers = false)

    @Test
    fun followersReturnsToSecondPageAtSamePosition() = verifyReturn(followers = true)

    @Test
    fun ownFollowingUnfollowBeforeNextPageKeepsEveryRemainingMember() {
        val route = AppPage.Relations("6005", false)
        page.value = route
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    RelationsPane(route.uid, route.followers) {}
                }
            }
        }
        awaitText("关注独有01")
        val owner = compose.runOnIdle { workspace.relationLists.getValue(route) }
        val initial = (7101..7110).map(Int::toString)
        assertEquals(initial, compose.runOnIdle { owner.users.map { it.id } })
        server.failOnce(String("follow".toCharArray()))
        compose.runOnIdle { owner.toggleFollow("7101", false) }
        compose.waitUntil(5_000) { workspace.snackbar.currentSnackbarData != null }
        compose.runOnIdle {
            val message =
                workspace.snackbar.currentSnackbarData
                    ?.visuals
                    ?.message
            assertEquals("关注状态更新失败，请重试", message)
            assertEquals(initial, owner.users.map { it.id })
            assertEquals(2, owner.nextPage)
            owner.toggleFollow("7101", false)
        }
        compose.waitUntil(5_000) { owner.users.none { it.id == "7101" } && !owner.loading }
        val list = compose.onNode(hasScrollAction())
        list.performScrollToNode(hasText("加载更多"))
        compose.onNodeWithText("加载更多").performClick()
        compose.waitUntil(5_000) { owner.nextPage == null && !owner.loading }
        val actual = compose.runOnIdle { owner.users.map { it.id } }
        val expected = (7102..7112).map(Int::toString) + listOf("7301", "7302")
        val remote =
            runBlocking {
                val first = (workspace.repository.userFriends("6005", 1) as WeiboResult.Success<UserPage>).value
                val second = (workspace.repository.userFriends("6005", 2) as WeiboResult.Success<UserPage>).value
                assertEquals(null, second.nextPage)
                (first.users + second.users).map { it.id }
            }
        assertEquals(expected, remote)
        assertEquals(remote, actual)
    }

    private fun verifyReturn(followers: Boolean) {
        val route = AppPage.Relations("6005", followers)
        page.value = route
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    if (page.value == route) RelationsPane(route.uid, route.followers) {}
                }
            }
        }
        awaitText(if (followers) "粉丝独有01" else "关注独有01")
        val list = compose.onNode(hasScrollAction())
        list.performScrollToNode(hasText("加载更多"))
        compose.onNodeWithText("加载更多").performClick()
        awaitText(if (followers) "粉丝独有11" else "关注独有11")
        list.performScrollToNode(hasText("互相关注02"))
        val target = compose.onNodeWithText("互相关注02")
        val before = target.fetchSemanticsNode().boundsInRoot.top
        target.performClick()
        target.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(AppPage.Profile("7302"), page.value)
            page.value = route
        }
        awaitText("互相关注02")
        assertEquals(before, target.fetchSemanticsNode().boundsInRoot.top, 2f)
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }
}
