package com.weiboreopen.app.ui.profile

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import coil3.ImageLoader
import com.weiboreopen.app.AppSource
import com.weiboreopen.app.AppWorkspace
import com.weiboreopen.app.LocalAppWorkspace
import com.weiboreopen.app.WeiboAppViewModel
import com.weiboreopen.app.openLoopbackDatabase
import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.Author
import com.weiboreopen.core.PostDetails
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.Status
import com.weiboreopen.core.UserProfile
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
class ProfileAlbumAccessibilityTest {
    @get:Rule
    val compose = createComposeRule()

    private var cleanup: (() -> Unit)? = null

    @After
    fun releaseProfileContent() {
        cleanup?.invoke()
    }

    @Test
    fun profileShowsPinAndRemovesItAfterRefresh() {
        val ordinary = post("1", emptyList()).copy(text = "合成正文")
        val current = mutableStateOf(ordinary.copy(details = ordinary.details.copy(isPinned = true)))
        withProfileContent { loader ->
            val state =
                ProfileUiState(
                    profile = UserProfileUi("author", "合成作者"),
                    posts = ProfileTimelineUiState(items = listOf(current.value)),
                )
            ProfileScreen(state, {}, loader)
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("置顶")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("置顶").assertIsDisplayed()
        compose.runOnIdle { current.value = ordinary }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("置顶")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("合成正文").assertIsDisplayed()
    }

    @Test
    fun returningFromAlbumDoesNotClampPreparedTimelineToTheHeader() {
        val posts = (1..24).map { post(it.toString(), emptyList()).copy(text = "合成正文$it") }
        val tab = mutableStateOf(ProfileTab.Posts)
        val state =
            ProfileUiState(
                profile = UserProfileUi("author", "合成作者"),
                posts = ProfileTimelineUiState(items = posts),
            )
        withProfileContent { loader -> ProfileScreen(state.copy(tab = tab.value), {}, loader) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("合成正文1")).fetchSemanticsNodes().isNotEmpty() }
        val verticalList =
            hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        compose.onNode(verticalList).performScrollToNode(hasText("合成正文20"))
        val row = compose.onNodeWithText("合成正文20")
        val before = row.fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { tab.value = ProfileTab.Media }
        compose.onNodeWithText("这里还没有图片微博。").assertIsDisplayed()
        compose.runOnIdle { tab.value = ProfileTab.Posts }
        assertEquals(before, row.fetchSemanticsNode().boundsInRoot.top, 2f)
    }

    @Test
    fun labelsAndClicksUseGlobalPictureIndexAcrossRows() {
        val pictures = (1..4).map { PostMedia.Picture("file:///synthetic-album-$it.jpg", null, null) }
        val state =
            ProfileUiState(
                profile = UserProfileUi("author", "合成作者"),
                tab = ProfileTab.Media,
                media =
                    ProfileTimelineUiState(
                        items = listOf(post("1", pictures.take(2)), post("2", pictures.drop(2))),
                    ),
            )
        val actions = mutableListOf<ProfileAction>()
        withProfileContent { loader -> ProfileScreen(state, { actions.add(it) }, loader) }
        compose.onNodeWithContentDescription("查看图片 3").performClick()
        compose.onNodeWithContentDescription("查看图片 4").performClick()
        assertEquals(
            listOf(ProfileAction.OpenAlbumPicture(pictures, 2), ProfileAction.OpenAlbumPicture(pictures, 3)),
            actions,
        )
    }

    @Test
    fun profileFollowOnlyWritesWhenDirectionIsKnown() {
        val following = mutableStateOf<Boolean?>(null)
        val writes = mutableListOf<ProfileAction.SetFollowing>()
        withProfileContent { loader ->
            ProfileScreen(
                ProfileUiState(profile = UserProfileUi("author", "合成作者", isFollowing = following.value)),
                { if (it is ProfileAction.SetFollowing) writes.add(it) },
                loader,
            )
        }
        compose.onNode(followLabel("关注") or followLabel("已关注") or followLabel("关注状态未知")).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(
                "Unknown state must not dispatch a follow write",
                emptyList<ProfileAction.SetFollowing>(),
                writes,
            )
            following.value = false
        }
        compose.onNode(followLabel("关注")).performTouchInput { click() }
        compose.runOnIdle { following.value = true }
        compose.onNode(followLabel("已关注")).performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(listOf(ProfileAction.SetFollowing("author", true)), writes)
        }
        compose.onNodeWithText("设为特别关注").assertIsDisplayed()
        compose.onNodeWithText("取消关注").performClick()
        compose.runOnIdle {
            assertEquals(
                listOf(
                    ProfileAction.SetFollowing("author", true),
                    ProfileAction.SetFollowing("author", false),
                ),
                writes,
            )
        }
    }

    @Test
    fun relationRowFollowOnlyWritesWhenDirectionIsKnown() {
        val following = mutableStateOf<Boolean?>(null)
        val writes = mutableListOf<Boolean>()
        withProfileContent {
            UserRelationRow(UserProfile("author", "合成作者", following = following.value), {}, { writes.add(it) })
        }
        assertFollowTouches(following, writes, true, false)
    }

    @Test
    fun profileHeaderShowsVerificationTierAndOnlyLabelsConfirmedMutualFollow() {
        val profile =
            mutableStateOf(
                UserProfileUi(
                    "author",
                    "合成作者",
                    isFollowing = true,
                    followsMe = true,
                    verified = true,
                    verificationType = 0,
                ),
            )
        withProfileContent { loader -> ProfileScreen(ProfileUiState(profile = profile.value), {}, loader) }

        compose.onNodeWithContentDescription("个人认证").assertIsDisplayed()
        compose.onNodeWithText("互相关注").assertIsDisplayed()

        compose.runOnIdle { profile.value = profile.value.copy(isFollowing = null, verificationType = 1) }
        compose.onNodeWithContentDescription("机构认证").assertIsDisplayed()
        compose.onNodeWithText("互相关注").assertDoesNotExist()
        compose.onNodeWithText("关注了你").assertDoesNotExist()
        compose.onNodeWithText("关注状态未知").assertDoesNotExist()

        compose.runOnIdle { profile.value = profile.value.copy(isFollowing = false) }
        compose.onNodeWithText("关注了你").assertIsDisplayed()
    }

    @Test
    fun relationRowShowsVerificationTierAndOnlyLabelsConfirmedMutualFollow() {
        val user =
            mutableStateOf(
                UserProfile("author", "合成作者", following = true, followMe = true, verified = true, verificationType = 0),
            )
        withProfileContent { UserRelationRow(user.value, {}, {}) }

        compose.onNodeWithContentDescription("个人认证", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("互相关注", substring = true, useUnmergedTree = true).assertIsDisplayed()

        compose.runOnIdle { user.value = user.value.copy(following = null, verificationType = 7) }
        compose.onNodeWithContentDescription("机构认证", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("互相关注", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("关注状态未知").assertDoesNotExist()

        compose.runOnIdle { user.value = user.value.copy(following = true, followMe = null, verificationType = null) }
        compose.onNodeWithContentDescription("已认证", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("互相关注", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    private fun <T> assertFollowTouches(
        following: MutableState<Boolean?>,
        writes: List<T>,
        follow: T,
        unfollow: T,
    ) {
        compose.onNode(followLabel("关注") or followLabel("已关注") or followLabel("关注状态未知")).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("Unknown state must not dispatch a follow write", emptyList<T>(), writes)
            following.value = false
        }
        compose.onNode(followLabel("关注")).performTouchInput { click() }
        compose.runOnIdle { following.value = true }
        compose.onNode(followLabel("已关注")).performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(follow, unfollow), writes) }
    }

    private fun followLabel(label: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(label)))

    private fun withProfileContent(content: @Composable (ImageLoader) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        val parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = openLoopbackDatabase(app, true)
        val api = WeiboAjaxClient("http://127.0.0.1:1", allowLoopback = true)
        val source = AppSource(api, database, WeiboRepository(api, database), parent, "loopback-isolated")
        val workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
        val loader = ImageLoader.Builder(app).build()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    content(loader)
                }
            }
        }
        cleanup = {
            loader.shutdown()
            runBlocking { source.retire().join() }
            database.close()
            parent.cancel()
        }
    }

    private fun post(
        id: String,
        pictures: List<PostMedia.Picture>,
    ) = Status(
        id = id,
        mblogId = id,
        author = Author("author", "合成作者", null),
        text = "",
        createdAt = null,
        details = PostDetails(false, AdSignals(false, null, null, null, false, false), false, false),
        media = pictures,
        repost = null,
    )
}
