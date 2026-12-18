package com.weiboreopen.app.ui.profile

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import coil3.ImageLoader
import com.weiboreopen.app.AppSource
import com.weiboreopen.app.AppWorkspace
import com.weiboreopen.app.LocalAppWorkspace
import com.weiboreopen.app.WeiboAppViewModel
import com.weiboreopen.app.openLoopbackDatabase
import com.weiboreopen.core.UserGender
import com.weiboreopen.core.UserProfileDetail
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
class ProfileDetailsAndHeaderTest {
    @get:Rule
    val compose = createComposeRule()

    private var cleanup: (() -> Unit)? = null

    @After
    fun releaseContent() {
        cleanup?.invoke()
    }

    @Test
    fun headerShowsGenderLocationDirectMessageAndSpecialFollowMenu() {
        val profile =
            mutableStateOf(
                UserProfileUi(
                    id = "author",
                    name = "林屿川",
                    bio = "常在山野，也拍城市。",
                    verified = true,
                    verificationType = 0,
                    verifiedReason = "科技博主",
                    isFollowing = true,
                    location = "广东 深圳",
                    gender = UserGender.Male,
                ),
            )
        val special = mutableStateOf(false)
        val actions = mutableListOf<ProfileAction>()
        withProfileContent { loader ->
            ProfileScreen(
                state = ProfileUiState(profile = profile.value, isSpecialFollow = special.value),
                onAction = { actions.add(it) },
                imageLoader = loader,
            )
        }

        compose.onNodeWithContentDescription("男").assertIsDisplayed()
        compose.onNodeWithText("广东 深圳").assertIsDisplayed()
        compose.onNodeWithContentDescription("私信").performClick()
        assertEquals(ProfileAction.OpenDirectMessage(profile.value), actions.last())

        compose.onNodeWithText("更多资料").performClick()
        assertEquals(ProfileAction.OpenDetails, actions.last())

        compose.onNodeWithText("已关注").performClick()
        compose.onNodeWithText("设为特别关注").performClick()
        assertEquals(ProfileAction.ToggleSpecialFollow("author", true), actions.last())

        compose.runOnIdle {
            special.value = true
            profile.value = profile.value.copy(gender = UserGender.Female)
        }
        compose.onNodeWithContentDescription("女").assertIsDisplayed()
        compose.onNodeWithText("特别关注").performClick()
        compose.onNodeWithText("取消特别关注").performClick()
        assertEquals(ProfileAction.ToggleSpecialFollow("author", false), actions.last())

        compose.runOnIdle {
            profile.value = profile.value.copy(gender = UserGender.Unknown, isSelf = true)
        }
        compose.onNodeWithContentDescription("男").assertDoesNotExist()
        compose.onNodeWithContentDescription("女").assertDoesNotExist()
        compose.onNodeWithContentDescription("私信").assertDoesNotExist()
        compose.onNodeWithText("特别关注").assertDoesNotExist()
    }

    @Test
    fun topBarSearchCollapsesByDefaultAndExpandsOnDemand() {
        val actions = mutableListOf<ProfileAction>()
        withProfileContent { loader ->
            ProfileScreen(
                state = ProfileUiState(profile = UserProfileUi("author", "合成作者")),
                onAction = { actions.add(it) },
                imageLoader = loader,
                topBarTitle = "用户主页",
                onBack = {},
            )
        }

        compose.onNodeWithText("用户主页").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索微博").assertDoesNotExist()

        compose.onNodeWithContentDescription("搜索主页微博").performClick()
        compose.onNodeWithText("取消").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索微博").performTextInput("日出")
        compose.onNodeWithContentDescription("搜索微博").performImeAction()
        assertEquals(ProfileAction.SearchUserPosts("author", "日出"), actions.last())

        compose.onNodeWithContentDescription("清空搜索").performClick()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("用户主页").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索微博").assertDoesNotExist()
    }

    @Test
    fun detailsSheetRendersLoadingRetryAndLazyLoadedSections() {
        val details =
            mutableStateOf(
                ProfileDetailsUiState(open = true, loading = true),
            )
        val actions = mutableListOf<ProfileAction>()
        val profile =
            UserProfileUi(
                id = "author",
                name = "林屿川",
                bio = "常在山野，也拍城市。",
                verifiedReason = "科技博主",
                location = "北京",
                gender = UserGender.Male,
                remark = "摄影好友",
            )
        withProfileContent { loader ->
            ProfileScreen(
                state = ProfileUiState(profile = profile, details = details.value),
                onAction = { actions.add(it) },
                imageLoader = loader,
            )
        }

        compose.onNodeWithText("摄影好友").assertIsDisplayed()
        compose.onNodeWithText("正在加载更多资料…").assertIsDisplayed()

        compose.runOnIdle {
            details.value = ProfileDetailsUiState(open = true, loading = false, error = "其余资料加载失败")
        }
        compose.onNodeWithText("其余资料加载失败").assertIsDisplayed()
        compose.onNodeWithText("重试").performClick()
        assertEquals(ProfileAction.RetryDetails, actions.last())

        compose.runOnIdle {
            details.value =
                ProfileDetailsUiState(
                    open = true,
                    loaded = true,
                    detail =
                        UserProfileDetail(
                            uid = "author",
                            createdAt = "2013-06-18",
                            birthday = "11-27 射手座",
                            ipLocation = "北京",
                            education = "中国美术学院",
                            career = "自由摄影师",
                        ),
                )
        }
        compose.onNodeWithText("账号资料").assertIsDisplayed()
        compose.onNodeWithText("2013-06-18").assertIsDisplayed()
        compose.onNodeWithText("11-27 射手座").assertIsDisplayed()
        compose.onNodeWithText("教育与职业").assertIsDisplayed()
        compose.onNodeWithText("中国美术学院").assertIsDisplayed()
        compose.onNodeWithText("自由摄影师").assertIsDisplayed()
    }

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
            parent.cancel()
            database.close()
        }
    }
}
