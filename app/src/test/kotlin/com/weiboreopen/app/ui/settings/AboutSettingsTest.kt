package com.weiboreopen.app.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.AppSource
import com.weiboreopen.app.AppWorkspace
import com.weiboreopen.app.BuildConfig
import com.weiboreopen.app.LocalAppWorkspace
import com.weiboreopen.app.WeiboAppViewModel
import com.weiboreopen.app.openLoopbackDatabase
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AboutSettingsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var workspace: AppWorkspace
    private lateinit var parent: CoroutineScope

    @Before
    fun setupWorkspace() {
        val app = RuntimeEnvironment.getApplication()
        parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = openLoopbackDatabase(app, true)
        val api = WeiboAjaxClient("http://127.0.0.1:1", allowLoopback = true)
        val source = AppSource(api, database, WeiboRepository(api, database), parent, "loopback-isolated")
        workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
    }

    @After
    fun closeWorkspace() {
        runBlocking { workspace.source.retire().join() }
        workspace.source.database.close()
        parent.cancel()
    }

    @Test
    fun swipingEitherWayPopsOneLevelIncludingTheOverview() {
        var exits = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    SettingsScreen(SettingsUiState(), {}, onBack = { exits++ })
                }
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("关于与帮助"))
        compose.onNodeWithText("关于与帮助").performClick()
        compose.onNodeWithText("使用说明与隐私").performScrollTo().performClick()
        compose.onNodeWithText("登录与会话").assertExists()
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.onNodeWithText("登录与会话").assertDoesNotExist()
        compose.onNodeWithText("使用说明与隐私").assertIsDisplayed()
        compose.onRoot().performTouchInput { swipeRight() }
        compose.onNodeWithText("关于与帮助").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, exits) }
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(1, exits) }
    }

    @Test
    fun opensLocalNotesWithoutDispatchAndReturnsToScrolledAbout() {
        val actions = mutableListOf<SettingsAction>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    SettingsScreen(SettingsUiState(), { actions.add(it) }, Modifier.height(260.dp))
                }
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("关于与帮助"))
        compose.onNodeWithText("关于与帮助").performClick()
        compose.onNodeWithText("VeBo").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("版本 ${BuildConfig.VERSION_NAME}").assertExists()
        compose.onNodeWithText("版本 ${BuildConfig.VERSION_NAME} ·", substring = true).assertDoesNotExist()
        compose.onNodeWithText("首个开发版本", substring = true).assertDoesNotExist()
        compose.onNodeWithText("阅读帮助").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("调试工具").assertDoesNotExist()
        compose.onNodeWithText("本地测试与诊断").assertDoesNotExist()
        val entry = compose.onNodeWithText("使用说明与隐私")
        entry.performScrollTo().assertIsDisplayed()
        val bounds = entry.fetchSemanticsNode().boundsInRoot
        entry.performClick()

        assertLocalNotesAreReadable()
        compose.runOnIdle { assertTrue(actions.isEmpty()) }
        compose.onNodeWithText("微博服务使用协议").assertDoesNotExist()
        compose.onNodeWithText("微博隐私政策").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(actions.isEmpty())
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        entry.assertIsDisplayed()
        assertEquals(bounds, entry.fetchSemanticsNode().boundsInRoot)
        entry.performClick()
        compose.onNodeWithContentDescription("返回").performClick()
        assertEquals(bounds, entry.fetchSemanticsNode().boundsInRoot)
    }

    private val project = mutableStateOf(ProjectUi())
    private val commands = mutableListOf<ProjectCommand>()

    private fun openSettings() {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    SettingsScreen(
                        SettingsUiState(project = project.value),
                        { commands.add((it as SettingsAction.Project).command) },
                        Modifier.height(260.dp),
                    )
                }
            }
        }
    }

    private fun openAbout() {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("关于与帮助"))
        compose.onNodeWithText("关于与帮助").performClick()
    }

    @Test
    fun projectLinksAndManualChecksDispatchOnlyOnTap() {
        openSettings()
        openAbout()
        compose.onNodeWithText("开源协议 · GPL-3.0").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("当前版本 v${BuildConfig.VERSION_NAME} · 手动检查更新").assertExists()
        compose.runOnIdle { assertTrue(commands.isEmpty()) }
        compose.onNodeWithText("在 GitHub 上支持 VeBo").performScrollTo().performClick()
        compose.onNodeWithText("反馈问题").performScrollTo().performClick()
        val check = compose.onNodeWithText("检查更新")
        check.performScrollTo().performClick()
        compose.runOnIdle { project.value = ProjectUi(phase = UpdatePhase.Checking) }
        check.assertIsNotEnabled()
        compose.runOnIdle { project.value = ProjectUi(phase = UpdatePhase.Current) }
        compose.onNodeWithText("已是最新版本", substring = true).assertExists()
        compose.runOnIdle { project.value = ProjectUi(phase = UpdatePhase.Failed, reason = "暂无可用发布版本") }
        compose.onNodeWithText("暂无可用发布版本", substring = true).assertExists()
        check.performScrollTo().performClick()
        compose.onNodeWithText("查看发布页面").performScrollTo().performClick()
        assertEquals(
            listOf(
                ProjectCommand.Repository,
                ProjectCommand.Issues,
                ProjectCommand.Check,
                ProjectCommand.Check,
                ProjectCommand.Releases,
            ),
            commands,
        )
    }

    @Test
    fun updateSheetFollowsAboutAndSupportsDownloadRecoveryAndInstallation() {
        val release =
            ProjectUi(
                phase = UpdatePhase.Available,
                version = "v2.0.0",
                notes = "优化滚动",
                hasApk = true,
                total = 2097152L,
            )
        project.value = release
        openSettings()
        val download = compose.onNodeWithText("直接下载更新")
        download.assertDoesNotExist()
        openAbout()
        compose.onNodeWithText("优化滚动").assertExists()
        download.performScrollTo().performClick()
        compose.runOnIdle { project.value = release.copy(phase = UpdatePhase.Downloading, downloaded = 1048576L) }
        compose.onNodeWithText("已下载 1.0 MB / 2.0 MB · 50%").assertExists()
        compose.onNodeWithText("取消下载").performScrollTo().performClick()
        compose.runOnIdle { project.value = release.copy(phase = UpdatePhase.DownloadFailed, reason = "网络中断") }
        compose.onNodeWithText("网络中断", substring = true).assertExists()
        compose.onNodeWithText("改为打开 Releases 页面 ↗").performScrollTo().performClick()
        compose.onNodeWithText("重试下载").performScrollTo().performClick()
        compose.runOnIdle { project.value = release.copy(phase = UpdatePhase.Permission) }
        compose.onNodeWithText("前往系统授权").performScrollTo().performClick()
        compose.runOnIdle { project.value = release.copy(phase = UpdatePhase.Ready) }
        compose.onNodeWithText("立即安装").performScrollTo().performClick()
        compose.runOnIdle { project.value = release }
        download.assertExists()
        compose.runOnIdle { project.value = release.copy(active = false) }
        download.assertDoesNotExist()
        assertEquals(
            listOf(
                ProjectCommand.Download,
                ProjectCommand.Cancel,
                ProjectCommand.Releases,
                ProjectCommand.Download,
                ProjectCommand.Authorize,
                ProjectCommand.Install,
            ),
            commands,
        )
    }

    @Test
    fun missingApkUsesReleasesAndHiddenAboutCannotOpenSheet() {
        openSettings()
        openAbout()
        compose.onNodeWithText("使用说明与隐私").performScrollTo().performClick()
        compose.runOnIdle { project.value = ProjectUi(phase = UpdatePhase.Available) }
        compose.onNodeWithText("GitHub Releases").assertDoesNotExist()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("直接下载更新").assertDoesNotExist()
        compose.onNodeWithText("GitHub Releases").performScrollTo().performClick()
        compose.onNodeWithText("暂不").performScrollTo().performClick()
        assertEquals(listOf(ProjectCommand.Releases, ProjectCommand.Dismiss), commands)
    }

    @Test
    fun invitationOnlyCountsAfterVisibleOnActiveOverviewAndLeavingIt() {
        val invite = ProjectUi(invite = true)
        project.value = invite
        openSettings()
        compose.waitForIdle()
        compose.runOnIdle { project.value = invite.copy(active = false) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("喜欢 VeBo 吗？"))
        compose.onNodeWithText("喜欢 VeBo 吗？").assertIsDisplayed()
        openAbout()
        compose.runOnIdle { project.value = invite }
        compose.waitForIdle()
        compose.runOnIdle { project.value = invite.copy(active = false) }
        compose.runOnIdle {
            assertTrue(commands.isEmpty())
            project.value = invite
        }
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("喜欢 VeBo 吗？"))
        compose.onNodeWithText("喜欢 VeBo 吗？").assertIsDisplayed()
        compose.runOnIdle { assertTrue(commands.isEmpty()) }
        openAbout()
        compose.runOnIdle { assertEquals(listOf(ProjectCommand.SeenInvite), commands) }
    }

    @Test
    fun invitationActionsAndFeatureSwitch() {
        val invite = ProjectUi(invite = true)
        project.value = invite
        openSettings()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("不再提醒"))
        compose.onNodeWithText("去 GitHub ↗").performScrollTo().performClick()
        compose.onNodeWithText("不再提醒").performScrollTo().performClick()
        compose.onNodeWithContentDescription("关闭邀请").performScrollTo().performClick()
        compose.runOnIdle { project.value = invite.copy(enabled = false) }
        compose.onNodeWithText("喜欢 VeBo 吗？").assertDoesNotExist()
        openAbout()
        compose.onNodeWithText("开源项目").assertDoesNotExist()
        assertEquals(
            listOf(ProjectCommand.SupportInvite, ProjectCommand.DismissInvite, ProjectCommand.DismissInvite),
            commands,
        )
    }

    private fun assertLocalNotesAreReadable() {
        val copyAnchors =
            listOf(
                "账号会话加密保存在本应用的私有存储中",
                "不附带微博凭据和设备标识",
                "草稿附件按账号在本机管理",
                "仅清理图片缓存",
                "清理全部缓存（含离线与阅读位置）",
                "两项都保留草稿和附件",
                "也会清理未领取的待处理分享",
                "已存入相册的文件仍保留",
            )
        for (anchor in copyAnchors) {
            compose.onNodeWithText(anchor, substring = true).performScrollTo().assertIsDisplayed()
        }
    }
}
