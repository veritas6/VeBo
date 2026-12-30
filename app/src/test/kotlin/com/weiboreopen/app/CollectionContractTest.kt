package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.app.ui.components.StatusAction
import com.weiboreopen.app.ui.profile.ProfileAction
import com.weiboreopen.app.ui.profile.ProfileTab
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CollectionContractTest(
    private val sidebar: Boolean,
    private val favorite: Boolean,
) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "sidebar={0}, favorite={1}")
        fun entries() = listOf(true, false).flatMap { side -> listOf(true, false).map { arrayOf(side, it) } }
    }

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val snackbar = SnackbarHostState()
    private lateinit var workspace: AppWorkspace
    private lateinit var parent: CoroutineScope
    private lateinit var server: MockWebServer
    private lateinit var model: WeiboAppViewModel

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        server = MockWebServer()
        val origin = server.url("/").toString().trimEnd('/')
        val api = WeiboAjaxClient(origin, allowLoopback = true)
        val database = openLoopbackDatabase(app, true)
        val repository = WeiboRepository(api, database, WeiboPayloads(origin))
        parent = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val source = AppSource(api, database, repository, parent, "loopback-isolated", initialUid = "6005")
        compose.runOnIdle {
            val factory = ViewModelProvider.AndroidViewModelFactory(app)
            model = ViewModelProvider(compose.activity, factory)[WeiboAppViewModel::class.java]
        }
        workspace = AppWorkspace(source, model, snackbar, app) {}
    }

    @After
    fun cleanup() {
        val retirement = compose.runOnIdle { workspace.source.retire() }
        compose.waitUntil(5_000) { retirement.isCompleted }
        workspace.source.database.close()
        parent.cancel()
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
        server.close()
    }

    private fun awaitMain(condition: () -> Boolean) {
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    private fun respond(body: String) = server.enqueue(MockResponse().setBody(body))

    private fun operations() = if (favorite) "destoryFavorites" to "createFavorites" else "cancelLike" to "setLike"

    private val action = if (favorite) StatusAction.Favorite else StatusAction.Like
    private val tab = if (favorite) ProfileTab.Favorites else ProfileTab.Liked
    private val initialRequests = if (sidebar) 1 else 3
    private val saved = if (favorite) SavedTab.Favorites else SavedTab.Likes

    @Test
    fun omittedFlagsDisableRollbackRemoveAndRestore() {
        val post = """{"id":42,"text_raw":"sample"}"""
        val items = if (favorite) """"favorites":[{"status":$post}]""" else """"statuses":[$post]"""
        val pane = activityOwner(workspace, false, saved)
        val profile = ProfileState(workspace, parent, null, false)
        if (!sidebar) {
            respond("""{"ok":1,"data":{"user":{"id":6005,"screen_name":"sample"}}}""")
            respond("""{"ok":1,"data":{"statuses":[$post]}}""")
            compose.runOnIdle { profile.ensureLoaded(0) }
            awaitMain { profile.state.posts.items.size == 1 }
            assertTrue(tab in profile.state.visibleTabs)
            val otherProfile = requireNotNull(profile.state.profile).copy(isSelf = false)
            val publicState = profile.state.copy(profile = otherProfile)
            assertTrue(tab !in publicState.visibleTabs)
            assertEquals(null, tab.viewerAction(otherProfile.isSelf))
            server.takeRequest()
            server.takeRequest()
        }
        respond("""{"ok":1,"data":{$items,"next_page":0}}""")
        compose.runOnIdle {
            if (sidebar) parent.launch { pane.ensureLoaded(saved) } else profile.perform(ProfileAction.SelectTab(tab))
        }

        fun rows() =
            if (sidebar) {
                pane.renderedPosts(workspace, action)
            } else {
                profile.renderedState().visibleTimeline.items
            }

        awaitMain { rows().isNotEmpty() }
        server.takeRequest()
        val member = rows().single()
        val raw = if (sidebar) pane.posts else profile.state.visibleTimeline.items
        assertEquals(null, raw.single().details.favorited)
        assertEquals(null, raw.single().details.liked)

        fun active() = workspace.displayedStatus(member).details.run { if (favorite) favorited else liked }

        assertEquals(true, active())
        val other = if (favorite) StatusAction.Like else StatusAction.Favorite
        val sibling = workspace.collectionRows(raw, other).single()
        val (disable, enable) = operations()
        listOf(disable, disable, enable).forEachIndexed { index, operation ->
            respond(if (index == 0) """{"ok":0,"msg":"failed"}""" else """{"ok":1}""")
            compose.runOnIdle { workspace.toggleEngagement(member, action) }
            awaitMain { server.requestCount >= index + initialRequests + 1 }
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/ajax/statuses/$operation", request.path)
            awaitMain { active() == (index != 1) && rows().isEmpty() == (index == 1) }
            val flags = workspace.displayedStatus(sibling).details
            assertEquals(true, if (favorite) flags.liked else flags.favorited)
        }
    }
}
