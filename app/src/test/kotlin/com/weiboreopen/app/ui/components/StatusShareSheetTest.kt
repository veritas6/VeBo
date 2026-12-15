package com.weiboreopen.app.ui.components

import android.content.ComponentName
import android.content.Intent
import androidx.activity.ComponentDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.MainActivity
import com.weiboreopen.app.buildShareChooserIntent
import com.weiboreopen.app.design.LocalReducedMotion
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboColors
import com.weiboreopen.core.Author
import com.weiboreopen.core.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatusShareSheetTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun shareSheetShowsPreviewAndDispatchesAllFiveActions() {
        val actions = mutableListOf<StatusShareAction>()
        val permalink = "https://weibo.com/1001/Abc123"
        compose.setContent {
            MaterialTheme {
                StatusShareSheet(
                    item = sampleCardItem(),
                    permalink = permalink,
                    onAction = actions::add,
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("分享微博").assertExists()
        compose.onNodeWithText("@测试作者").assertExists()
        compose.onNodeWithText("分享面板正文预览").assertExists()
        compose.onNodeWithText(permalink).assertExists()

        listOf("复制正文", "复制链接", "保存长图", "快速转发", "系统分享").forEach { label ->
            compose.onNodeWithText(label).performClick()
        }
        compose.runOnIdle {
            assertEquals(
                listOf(
                    StatusShareAction.CopyText,
                    StatusShareAction.CopyLink,
                    StatusShareAction.SaveLongImage,
                    StatusShareAction.FastRepost,
                    StatusShareAction.SystemShare,
                ),
                actions,
            )
        }
    }

    @Test
    fun shareSheetHidesCopyLinkWhenPermalinkMissingAndChooserExcludesSelf() {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalWeiboColors provides WeiboColors.Dark) {
                    StatusShareSheet(
                        item = sampleCardItem(),
                        permalink = null,
                        onAction = {},
                        onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("复制链接").assertDoesNotExist()
        compose.onNodeWithText("复制正文").assertExists()
        compose.onNodeWithText("系统分享").assertExists()

        val app = RuntimeEnvironment.getApplication()
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "hello")
        val chooser = app.buildShareChooserIntent(send, "分享内容")
        val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)
        assertTrue(excluded?.contains(ComponentName(app, MainActivity::class.java)) == true)
    }

    @Test
    fun morphRetainsOneSheetAndRejectsStaleAndRepeatedActions() {
        var sharing by mutableStateOf(false)
        val calls = mutableListOf<String>()
        compose.setContent {
            StatusSheetHost(
                sampleCardItem(),
                StatusMoreCapabilities(),
                null,
                sharing,
                StatusSheetActions(
                    onMore = {
                        calls += "more"
                        sharing = true
                    },
                    onShare = { calls += "share" },
                    onDismiss = {},
                ),
            )
        }
        val sheet = compose.onNodeWithTag("status-sheet").fetchSemanticsNode().id
        val share =
            compose
                .onNodeWithText("分享")
                .fetchSemanticsNode()
                .config[SemanticsActions.OnClick]
                .action!!
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            share()
            share()
        }
        compose.mainClock.advanceTimeBy(64)
        compose.onAllNodesWithTag("status-sheet").assertCountEquals(1)
        compose.runOnIdle { share() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(sheet, compose.onNodeWithTag("status-sheet").fetchSemanticsNode().id)
        val repost =
            compose
                .onNodeWithText("快速转发")
                .fetchSemanticsNode()
                .config[SemanticsActions.OnClick]
                .action!!
        compose.runOnIdle {
            repost()
            repost()
        }
        assertEquals(listOf("more", "share"), calls)
    }

    @Test
    fun systemBackDismissesOnceDuringMorph() {
        verifyMidMorphDismissal {
            compose.runOnIdle {
                val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
                dialog.onBackPressedDispatcher.onBackPressed()
            }
        }
    }

    @Test
    fun scrimTapDismissesOnceDuringMorph() {
        verifyMidMorphDismissal {
            compose
                .onNode(isRoot() and hasAnyDescendant(hasTestTag("status-sheet")))
                .performTouchInput { click(center.copy(y = 24.dp.toPx())) }
        }
    }

    private fun verifyMidMorphDismissal(dismiss: () -> Unit) {
        var dismissed = 0
        var open by mutableStateOf(true)
        var sharing by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalReducedMotion provides false) {
                if (open) {
                    StatusSheetHost(
                        sampleCardItem(),
                        StatusMoreCapabilities(),
                        null,
                        sharing,
                        StatusSheetActions(
                            onMore = { sharing = true },
                            onShare = { error("Unexpected share action") },
                            onDismiss = {
                                dismissed++
                                open = false
                            },
                            onBack = { sharing = false },
                        ),
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("分享").performClick()
        // Publish the click before counting frames on the paused test clock.
        compose.runOnIdle { Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeBy(64)
        compose.runOnIdle { assertTrue(sharing) }
        dismiss()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(1, dismissed)
        compose.onNodeWithTag("status-sheet").assertDoesNotExist()
    }

    @Test
    fun backToMoreKeepsSheetOpenAndShareCanBeSelectedAgain() {
        var sharing by mutableStateOf(false)
        var dismissed = 0
        compose.setContent {
            StatusSheetHost(
                sampleCardItem(),
                StatusMoreCapabilities(),
                null,
                sharing,
                StatusSheetActions(
                    onMore = { sharing = true },
                    onShare = { error("Unexpected share action") },
                    onDismiss = { dismissed++ },
                    onBack = { sharing = false },
                ),
            )
        }
        val sheet = compose.onNodeWithTag("status-sheet").fetchSemanticsNode().id
        compose.onNodeWithText("分享").performClick()
        compose.onNodeWithContentDescription("返回更多").performClick()
        compose.onNodeWithText("分享微博").assertDoesNotExist()
        assertEquals(sheet, compose.onNodeWithTag("status-sheet").fetchSemanticsNode().id)
        compose.onNodeWithText("分享").performClick()
        compose.onNodeWithText("分享微博").assertExists()
        assertEquals(0, dismissed)
    }

    private fun sampleCardItem(): StatusCardItem =
        StatusCardItem(
            id = "9001",
            author = Author("1001", "测试作者", null, verified = true),
            timeLabel = "12-11 18:00",
            spans = listOf(TextSpan.Plain("分享面板正文预览")),
            media = emptyList(),
            engagement = StatusEngagement(reposts = 1, comments = 2, likes = 3),
            isLongText = false,
        )
}
