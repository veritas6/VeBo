package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.core.DESKTOP_USER_AGENT
import com.weiboreopen.core.Session
import com.weiboreopen.core.SessionStore
import com.weiboreopen.core.Status
import com.weiboreopen.core.VaultCipher
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.fixtureAccountVault
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PostOwnershipMenuTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val application = RuntimeEnvironment.getApplication()
    private val displayedWorkspace = mutableStateOf<AppWorkspace?>(null)
    private lateinit var model: WeiboAppViewModel
    private lateinit var posts: Map<String, Status>

    @Test
    fun coldStartDistinguishesOwnAndOtherPostBeforeOpeningProfile() {
        start(firstUid = "6005")
        showPost(workspace(), "1005")
        assertActions(own = true, other = false)
        showPost(workspace(), "1004")
        assertActions(own = false, other = true)
    }

    @Test
    fun accountWithoutKnownUidOnlyShowsPublicActions() {
        start(firstUid = null)
        showPost(workspace(), "1005")
        assertActions(own = false, other = false)
    }

    @Test
    fun switchingAndSigningOutInvalidateTheOpenMenuAndItsConfirmation() {
        start(firstUid = "6005")
        val first = workspace()
        showPost(first, "1005")
        openDeleteConfirmation()
        compose.runOnIdle { model.switchAccount("fixture-b") }
        compose.onNodeWithText("删除微博？").assertDoesNotExist()
        assertActions(own = false, other = false)
        awaitTransition { model.source.value !== first.source }
        compose.onNodeWithText("删除微博？").assertDoesNotExist()
        compose.runOnIdle { model.syncActiveAccountProfile(first.source, "6005", "过期的脱敏甲", null) }

        val second = workspace()
        showPost(second, "1005")
        assertActions(own = false, other = true)
        showPost(second, "1004")
        assertActions(own = true, other = false)
        compose.onNodeWithText("修改可见范围").performScrollTo().performClick()
        compose.onNodeWithText("可见范围").assertExists()
        compose.runOnIdle { model.signOut() }
        compose.onNodeWithText("可见范围").assertDoesNotExist()
        assertActions(own = false, other = false)
        awaitTransition { !model.state.value.loggedIn }
        compose.onNodeWithText("可见范围").assertDoesNotExist()
    }

    private fun start(firstUid: String?) {
        val cipher =
            object : VaultCipher {
                override fun encrypt(payload: ByteArray) = payload.copyOf()

                override fun decrypt(bytes: ByteArray) = bytes.copyOf()
            }
        val store = SessionStore(fixtureAccountVault(folder.root, cipher) { false })
        runBlocking {
            val session = Session("", "", DESKTOP_USER_AGENT, 1L, true)
            store.upsertAccount("fixture-a", firstUid, "脱敏甲", null, session)
            store.upsertAccount("fixture-b", "6004", "脱敏乙", null, session, makeActive = false)
            val raw =
                application.assets
                    .open("sanitized/friends-1.json")
                    .bufferedReader()
                    .use { it.readText() }
            val data = Json.parseToJsonElement(raw).jsonObject
            val timeline = data.getValue("data").jsonObject
            val statuses = timeline.getValue("statuses").jsonArray
            val payloads = WeiboPayloads()
            posts = statuses.mapNotNull { payloads.status(it) }.associateBy(Status::id)
        }
        compose.runOnIdle {
            val factory =
                object : ViewModelProvider.Factory {
                    override fun <T : ViewModel> create(modelClass: Class<T>): T =
                        requireNotNull(modelClass.cast(WeiboAppViewModel(application) { store }))
                }
            model = ViewModelProvider(compose.activity, factory)[WeiboAppViewModel::class.java]
            model.initialize(forceLoopback = false)
        }
        awaitTransition { model.state.value.ready || model.state.value.message != null }
        check(model.state.value.ready && model.state.value.loggedIn) {
            "Synthetic session failed to load: ${model.state.value.message}"
        }
        compose.setContent {
            MaterialTheme {
                displayedWorkspace.value?.let { workspace ->
                    key(workspace) {
                        CompositionLocalProvider(LocalAppWorkspace provides workspace) { AppOverlays() }
                    }
                }
            }
        }
    }

    private fun workspace(): AppWorkspace =
        AppWorkspace(requireNotNull(model.source.value), model, SnackbarHostState(), compose.activity) {}

    private fun showPost(
        workspace: AppWorkspace,
        postId: String,
    ) {
        compose.runOnIdle {
            workspace.moreSheetPost = posts.getValue(postId)
            displayedWorkspace.value = workspace
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("复制正文")).fetchSemanticsNodes().size == 1 }
    }

    private fun awaitTransition(done: () -> Boolean) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy && done()
        }
    }

    private fun assertActions(
        own: Boolean,
        other: Boolean,
    ) {
        listOf("删除微博", "修改可见范围").forEach { assertAction(it, own) }
        listOf("特别关注", "屏蔽作者", "拉黑作者").forEach { assertAction(it, other) }
        listOf("复制正文", "分享", "保存长图", "隐藏微博", "屏蔽关键词").forEach { assertAction(it, true) }
        assertAction("打开网页", false)
    }

    private fun assertAction(
        label: String,
        visible: Boolean,
    ) {
        val row = compose.onNodeWithText(label)
        if (visible) row.assertExists() else row.assertDoesNotExist()
    }

    private fun openDeleteConfirmation() {
        compose.onNodeWithText("删除微博").performScrollTo().performClick()
        compose.onNodeWithText("删除微博？").assertExists()
    }
}
