package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.engine.MuteRuleType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpecialFollowStateTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val responses = SpecialFollowResponses()
    private val snackbar = SnackbarHostState()
    private lateinit var workspace: AppWorkspace
    private lateinit var parent: CoroutineScope
    private lateinit var server: MockWebServer
    private lateinit var model: WeiboAppViewModel

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        server = MockWebServer().apply { dispatcher = responses }
        val origin = server.url("/").toString().trimEnd('/')
        val api = WeiboAjaxClient(origin, allowLoopback = true)
        val database = openLoopbackDatabase(app, true)
        val repository = WeiboRepository(api, database, WeiboPayloads(origin))
        parent = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val source = AppSource(api, database, repository, parent, "special-follow-test", initialUid = "6005")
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

    @Test
    fun coldStartReadsSpecialFollowAndUnfollowClearsSpecialState() {
        responses.following = true
        responses.specialFollow = true
        openProfile()

        awaitButton("特别关注")
        button("特别关注").performClick()
        compose.onNodeWithText("取消特别关注").performClick()
        awaitButton("已关注")

        responses.omitSpecialResult = true
        button("已关注").performClick()
        compose.onNodeWithText("设为特别关注").performClick()
        awaitMain { snackbar.currentSnackbarData?.visuals?.message == "特别关注更新失败，请重试" }
        compose.runOnIdle { snackbar.currentSnackbarData?.dismiss() }
        awaitButton("已关注")

        responses.omitSpecialResult = false
        button("已关注").performClick()
        compose.onNodeWithText("设为特别关注").performClick()
        awaitButton("特别关注")

        button("特别关注").performClick()
        compose.onNodeWithText("取消关注").performClick()
        awaitMain { responses.writes.size == 4 }
        awaitButton("关注")

        button("关注").performClick()
        awaitMain { responses.writes.size == 5 }
        awaitButton("已关注")
        assertEquals(false, workspace.specialFollows[SPECIAL_TARGET])
        assertEquals(
            listOf(
                "POST /ajax/friendships/specialDestory touid=$SPECIAL_TARGET",
                "POST /ajax/friendships/specialAdd touid=$SPECIAL_TARGET",
                "POST /ajax/friendships/specialAdd touid=$SPECIAL_TARGET",
                "POST /ajax/friendships/destory uid=$SPECIAL_TARGET",
                "POST /ajax/friendships/create friend_uid=$SPECIAL_TARGET",
            ),
            responses.writes.toList(),
        )
    }

    @Test
    fun confirmRelationFollowUpdatesOpenProfileAndClearsSpecialFollow() {
        responses.following = true
        responses.specialFollow = true
        openProfile()
        awaitButton("特别关注")

        compose.runOnIdle { workspace.confirmRelationFollow(SPECIAL_TARGET, false) }
        awaitButton("关注")
        assertEquals(false, workspace.specialFollows[SPECIAL_TARGET])

        compose.runOnIdle { workspace.confirmRelationFollow(SPECIAL_TARGET, true) }
        awaitButton("已关注")
        assertEquals(false, workspace.specialFollows[SPECIAL_TARGET])
    }

    @Test
    fun blockAuthorRequiresServerConfirmationAndClearsRelationOnSuccess() {
        responses.following = true
        responses.specialFollow = true
        openProfile()
        awaitButton("特别关注")

        val postId = "9901"

        responses.rejectBlock = true
        compose.runOnIdle {
            workspace.setUserBlocked(SPECIAL_TARGET, "特关作者", blocked = true) { workspace.hidePostLocally(postId) }
        }
        awaitMain { snackbar.currentSnackbarData?.visuals?.message == "拉黑失败，请重试" }
        compose.runOnIdle { snackbar.currentSnackbarData?.dismiss() }
        assertEquals(null, workspace.hidden[postId])
        val rulesAfterFailure = runBlocking { workspace.repository.observeMuteRules().first() }
        assertEquals(
            emptyList<String>(),
            rulesAfterFailure.filter { it.type == MuteRuleType.BLOCKED_USER }.map { it.pattern },
        )
        assertEquals(true, workspace.specialFollows[SPECIAL_TARGET])

        responses.rejectBlock = false
        compose.runOnIdle {
            workspace.setUserBlocked(SPECIAL_TARGET, "特关作者", blocked = true) { workspace.hidePostLocally(postId) }
        }
        awaitMain { snackbar.currentSnackbarData?.visuals?.message == "已拉黑 @特关作者" }
        awaitButton("解除黑名单")
        assertEquals(true, workspace.hidden[postId])
        assertEquals(false, workspace.specialFollows[SPECIAL_TARGET])
        val rulesAfterSuccess = runBlocking { workspace.repository.observeMuteRules().first() }
        assertEquals(
            listOf(SPECIAL_TARGET),
            rulesAfterSuccess.filter { it.type == MuteRuleType.BLOCKED_USER }.map { it.pattern },
        )
        assertEquals(
            listOf(
                "POST /ajax/statuses/filterUser uid=$SPECIAL_TARGET",
                "POST /ajax/statuses/filterUser uid=$SPECIAL_TARGET",
            ),
            responses.writes.toList(),
        )
    }

    @Test
    fun profileMenuBlockAndHeaderUnblockUpdateStateAndLocalRules() {
        responses.following = true
        responses.specialFollow = true
        responses.blocked = false
        openProfile()
        awaitButton("特别关注")

        compose.onNodeWithContentDescription("作者更多").performClick()
        compose.onNodeWithText("加入黑名单").performClick()
        compose.onNodeWithText("拉黑").performClick()
        awaitMain { snackbar.currentSnackbarData?.visuals?.message == "已拉黑 @特关作者" }
        compose.runOnIdle { snackbar.currentSnackbarData?.dismiss() }
        awaitButton("解除黑名单")
        assertEquals(true, workspace.blockedUsers[SPECIAL_TARGET])
        assertEquals(false, workspace.specialFollows[SPECIAL_TARGET])

        button("解除黑名单").performClick()
        compose.onAllNodes(exactLabel("解除黑名单"))[1].performClick()
        awaitMain { snackbar.currentSnackbarData?.visuals?.message == "已解除拉黑 @特关作者" }
        awaitButton("关注")
        assertEquals(false, workspace.blockedUsers[SPECIAL_TARGET])
        val rulesAfterUnblock = runBlocking { workspace.repository.observeMuteRules().first() }
        assertEquals(
            emptyList<String>(),
            rulesAfterUnblock.filter { it.type == MuteRuleType.BLOCKED_USER }.map { it.pattern },
        )
        assertEquals(
            listOf(
                "POST /ajax/statuses/filterUser uid=$SPECIAL_TARGET",
                "POST /ajax/statuses/deleteFilters uid=$SPECIAL_TARGET",
            ),
            responses.writes.toList(),
        )
    }

    private fun openProfile() {
        compose.runOnIdle { model.initialize(true, true) }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready) { "Isolation startup failed: ${model.state.value.message}" }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    AppContent(
                        AppPage.Profile(SPECIAL_TARGET),
                        HomeTab.Feed,
                        M0State(false, true, ready = true),
                        FeedRetap(),
                        {},
                        {},
                        {},
                    )
                }
            }
        }
        awaitMain { compose.onAllNodes(hasText("特关作者")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitButton(label: String) {
        awaitMain { compose.onAllNodes(exactLabel(label) and isEnabled()).fetchSemanticsNodes().size == 1 }
    }

    private fun button(label: String) = compose.onNode(exactLabel(label))

    private fun exactLabel(label: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(label)))

    private fun awaitMain(condition: () -> Boolean) {
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }
}

private const val SPECIAL_TARGET = "7399"

private class SpecialFollowResponses : Dispatcher() {
    val writes = CopyOnWriteArrayList<String>()

    @Volatile
    var following = true

    @Volatile
    var specialFollow = true

    @Volatile
    var omitSpecialResult = false

    @Volatile
    var blocked = false

    @Volatile
    var rejectBlock = false

    override fun dispatch(request: RecordedRequest): MockResponse =
        when (val path = request.requestUrl?.encodedPath) {
            "/ajax/profile/info" -> json("""{"ok":1,"data":{"user":${user()},"block":$blocked}}""")
            "/ajax/statuses/mymblog" -> json("""{"ok":1,"data":{"list":[]}}""")
            "/ajax/friendships/create" -> handleFollow(request, path, true)
            "/ajax/friendships/destory" -> handleFollow(request, path, false)
            "/ajax/friendships/specialAdd" -> handleSpecial(request, path, true)
            "/ajax/friendships/specialDestory" -> handleSpecial(request, path, false)
            "/ajax/statuses/filterUser" -> handleBlock(request, path)
            "/ajax/statuses/deleteFilters" -> handleUnblock(request, path)
            else -> MockResponse().setResponseCode(404)
        }

    private fun handleFollow(
        request: RecordedRequest,
        path: String,
        enable: Boolean,
    ): MockResponse {
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        val key = if (enable) "friend_uid" else "uid"
        val id = body.getValue(key).jsonPrimitive.content
        writes += "${request.method} $path $key=$id"
        following = enable
        if (!enable) specialFollow = false
        return json("""{"ok":1,"data":{"user":${user()}}}""")
    }

    private fun handleSpecial(
        request: RecordedRequest,
        path: String,
        enable: Boolean,
    ): MockResponse {
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        val id = body.getValue("touid").jsonPrimitive.content
        writes += "${request.method} $path touid=$id"
        if (omitSpecialResult) return json("""{"ok":1}""")
        specialFollow = enable
        return json("""{"ok":1,"result":true}""")
    }

    private fun handleBlock(
        request: RecordedRequest,
        path: String,
    ): MockResponse {
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        val id = body.getValue("uid").jsonPrimitive.content
        val allFlags =
            body.getValue("status").jsonPrimitive.content == "1" &&
                body.getValue("interact").jsonPrimitive.content == "1" &&
                body.getValue("follow").jsonPrimitive.content == "1"
        writes += "${request.method} $path uid=$id"
        return if (!allFlags || rejectBlock) {
            MockResponse().setResponseCode(503)
        } else {
            blocked = true
            following = false
            specialFollow = false
            json("""{"ok":1}""")
        }
    }

    private fun handleUnblock(
        request: RecordedRequest,
        path: String,
    ): MockResponse {
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        val id = body.getValue("uid").jsonPrimitive.content
        writes += "${request.method} $path uid=$id"
        return if (rejectBlock) {
            MockResponse().setResponseCode(503)
        } else {
            blocked = false
            json("""{"ok":1}""")
        }
    }

    private fun user(): String =
        """{"id":$SPECIAL_TARGET,"idstr":"$SPECIAL_TARGET","screen_name":"特关作者",""" +
            """"following":$following,"special_follow":$specialFollow}"""

    private fun json(body: String): MockResponse =
        MockResponse().setHeader("Content-Type", "application/json; charset=UTF-8").setBody(body)
}
