package com.weiboreopen.app

import android.content.ClipboardManager
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Looper
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.app.design.LocalReducedMotion
import com.weiboreopen.app.ui.components.RichBodySelectionUiTest.SelectionMagnifierShadow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp", shadows = [SelectionMagnifierShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ImageViewerSelectionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var reducedMotion by mutableStateOf<Boolean?>(null)
    private var landscapeViewport by mutableStateOf<Boolean?>(null)
    private var landscapeWidth by mutableStateOf(720.dp)

    @Before
    fun setup() {
        val application = RuntimeEnvironment.getApplication()
        val model =
            compose.runOnIdle {
                ViewModelProvider(
                    compose.activity,
                    ViewModelProvider.AndroidViewModelFactory(application),
                )[WeiboAppViewModel::class.java].also { it.initialize(true, true) }
            }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready)
        val source = requireNotNull(model.source.value)
        val state = model.state.value
        compose.setContent {
            val landscape = landscapeViewport
            val configuration = Configuration(LocalConfiguration.current)
            val viewport =
                if (landscape == null) {
                    Modifier
                } else {
                    configuration.orientation =
                        if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                    Modifier
                        .wrapContentSize(Alignment.TopStart, unbounded = true)
                        .size(if (landscape) landscapeWidth else 400.dp, if (landscape) 360.dp else 800.dp)
                }
            CompositionLocalProvider(
                LocalConfiguration provides configuration,
                LocalReducedMotion provides reducedMotion,
            ) {
                Box(viewport) { MaterialTheme { WeiboApp(model, source, state) } }
            }
        }
    }

    @After
    fun cleanup() {
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
    }

    @Test
    fun openingImageDisposesOldSelectionAndClosingAllowsFreshCopy() {
        openDetail()
        selectWord()
        assertTrue("Selection must have visible handles before opening image", handleCount() > 0)
        compose.onNodeWithContentDescription("查看图片 1").performClick()
        awaitCloseButton()
        assertEquals("No underlying selection handles may survive the viewer", 0, handleCount())
        compose.onNodeWithContentDescription("关闭").performClick()
        awaitCloseDismissed()
        assertEquals("Closing the viewer must not revive the previous selection", 0, handleCount())
        selectWord()
        assertTrue("Reader must be able to select again", handleCount() > 0)
        assertEquals("AVC", copySelection(body()))
    }

    @Test
    fun singleTapOnImageDismissesViewerBackToDetail() {
        openDetail()
        compose.onNodeWithContentDescription("查看图片 1").performClick()
        awaitCloseButton()
        compose.onRoot().performTouchInput { click(center) }
        awaitCloseDismissed()
        compose.awaitText("微博正文", substring = true, timeoutMillis = 8_000)
    }

    @Test
    fun saveIsOnlyInOverflowAlongsideSharing() {
        openDetail()
        compose.onNodeWithContentDescription("查看图片 1").performClick()
        awaitCloseButton()
        compose.onNodeWithContentDescription("保存原图").assertDoesNotExist()
        compose.onNodeWithText("下载图片").assertDoesNotExist()
        compose.onNodeWithText("保存原图").assertDoesNotExist()
        compose.onNodeWithContentDescription("更多图片选项").performClick()
        compose.onNodeWithTag("media-options").assertExists()
        compose.onNodeWithText("下载图片").assertExists()
        compose.onNodeWithText("系统分享").assertExists()
        compose.onNodeWithText("保存原图").assertDoesNotExist()
        compose.onNodeWithText("下载原图").assertDoesNotExist()
        compose.onNodeWithText("复制图片链接").assertDoesNotExist()
    }

    @Test
    fun upwardSwipeReturnsToDetail() {
        openDetail()
        compose.onNodeWithContentDescription("查看图片 1").performClick()
        awaitCloseButton()
        compose.onRoot().performTouchInput { swipeUp(startY = centerY, endY = height * 0.2f, durationMillis = 700) }
        awaitCloseDismissed()
        compose.awaitText("微博正文", substring = true, timeoutMillis = 8_000)
    }

    @Test
    fun reducedMotionDragTracksDistanceAtFullWidthAndSnapsBackBeforeThreshold() {
        compose.runOnIdle { reducedMotion = true }
        openDetail()
        compose.onNodeWithContentDescription("查看图片 1").performClick()
        awaitCloseButton()
        val image = compose.onNodeWithContentDescription("全屏图片")
        val initial = image.fetchSemanticsNode().boundsInRoot
        val distance = with(compose.density) { 60.dp.toPx() }
        compose.onRoot().performTouchInput {
            down(center)
            moveTo(center + Offset(0f, distance / 2f), delayMillis = 250)
            moveTo(center + Offset(0f, distance), delayMillis = 250)
        }
        val dragged = image.fetchSemanticsNode().boundsInRoot
        assertEquals(initial.top + distance, dragged.top, 1f)
        assertEquals(initial.width, dragged.width, 1f)
        compose.onRoot().performTouchInput { up() }
        assertEquals(initial, image.fetchSemanticsNode().boundsInRoot)
        compose.onRoot().performTouchInput { swipeDown(startY = centerY, endY = height * 0.8f, durationMillis = 1000) }
        awaitCloseDismissed()
        compose.awaitText("微博正文", substring = true, timeoutMillis = 8_000)
    }

    @Test
    fun reducedMotionDoubleTapKeepsViewerThenSlowDragClosesIt() {
        compose.runOnIdle { reducedMotion = true }
        openDetail()
        compose.onNodeWithContentDescription("查看图片 1").performClick()
        awaitCloseButton()
        compose.onRoot().performTouchInput { doubleClick(center) }
        compose.onRoot().performTouchInput { swipeDown(startY = centerY, endY = height * 0.8f, durationMillis = 1000) }
        compose.onNodeWithContentDescription("关闭").assertExists()
        compose.onRoot().performTouchInput { doubleClick(center) }
        compose.onRoot().performTouchInput { swipeDown(startY = centerY, endY = height * 0.8f, durationMillis = 1000) }
        awaitCloseDismissed()
        compose.awaitText("微博正文", substring = true, timeoutMillis = 8_000)
    }

    @Test
    fun landscapeImageKeepsDetailPositionThroughBackCancellationAndExit() {
        compose.runOnIdle { landscapeViewport = false }
        openDetail()
        val portraitBounds = body().fetchSemanticsNode().boundsInRoot
        compose.onNodeWithContentDescription("查看图片 1").performClick()
        awaitCloseButton()
        compose.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, compose.activity.requestedOrientation)
            landscapeViewport = true
        }
        compose.runOnIdle {
            val back = compose.activity.onBackPressedDispatcher
            back.dispatchOnBackStarted(BackEventCompat(0f, 100f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(50f, 100f, 0.5f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackCancelled()
        }
        compose.onNodeWithContentDescription("关闭").assertExists()
        compose.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, compose.activity.requestedOrientation)
            compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        awaitCloseDismissed()
        compose.runOnIdle {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, compose.activity.requestedOrientation)
        }
        assertEquals(portraitBounds, body().fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { landscapeViewport = false }
        assertEquals(portraitBounds, body().fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun landscapeSplitWindowResizesDetailAfterClosingImage() {
        compose.runOnIdle {
            val activity = compose.activity
            shadowOf(activity).setInMultiWindowMode(true)
            activity.onMultiWindowModeChanged(true, activity.resources.configuration)
            landscapeViewport = false
        }
        openDetail()
        compose.onNodeWithContentDescription("查看图片 1").performClick()
        awaitCloseButton()
        compose.runOnIdle {
            landscapeWidth = 480.dp
            landscapeViewport = true
        }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        awaitCloseDismissed()
        val narrowWidth = body().fetchSemanticsNode().size.width
        compose.runOnIdle { landscapeWidth = 560.dp }
        val wideWidth = body().fetchSemanticsNode().size.width
        assertTrue(
            "Detail width should grow after resizing the landscape window: $narrowWidth to $wideWidth",
            wideWidth > narrowWidth,
        )
    }

    private fun awaitCloseButton() {
        compose.waitUntil(8_000) {
            compose.onAllNodesWithContentDescription("关闭").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitCloseDismissed() {
        compose.waitUntil(8_000) {
            compose.onAllNodesWithContentDescription("关闭").fetchSemanticsNodes().isEmpty()
        }
    }

    private fun openDetail() {
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("搜索").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("搜索").performClick()
        val input = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetText))
        input.performTextReplacement("AVC")
        input.performImeAction()
        compose.awaitText(BODY, substring = true, timeoutMillis = 8_000)
        val resultBody =
            compose.onNode(
                SemanticsMatcher("open result body") {
                    it.config.getOrNull(SemanticsActions.OnClick)?.label == "打开微博正文"
                },
            )
        val resultLayouts = mutableListOf<TextLayoutResult>()
        resultBody.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(resultLayouts) }
        val resultLayout = resultLayouts.single()
        val avcOffset =
            resultLayout.layoutInput.text.text
                .indexOf("AVC")
        check(avcOffset >= 0) { "Result body is missing AVC text" }
        resultBody.performTouchInput { click(resultLayout.getBoundingBox(avcOffset).center) }
        compose.awaitText("微博正文", substring = true, timeoutMillis = 8_000)
        compose.awaitText(BODY, substring = true, timeoutMillis = 8_000)
    }

    private fun body(): SemanticsNodeInteraction {
        val candidates = compose.onAllNodes(hasText(BODY, substring = true), useUnmergedTree = true)
        val nodes = candidates.fetchSemanticsNodes()
        val exposed = compose.onNodeWithText(BODY, substring = true).fetchSemanticsNode().boundsInRoot
        return candidates[nodes.indices.minBy { (nodes[it].boundsInRoot.center - exposed.center).getDistance() }]
    }

    private fun selectWord() {
        val body = body()
        val layouts = mutableListOf<TextLayoutResult>()
        body.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val offset =
            layout.layoutInput.text.text
                .indexOf("AVC") + 1
        val point = layout.getBoundingBox(offset).center
        body.performTouchInput { longClick(point) }
    }

    private fun handleCount(): Int =
        compose
            .onAllNodes(
                SemanticsMatcher("selection handle") { node ->
                    node.config.any { it.key.name == "SelectionHandleInfo" }
                },
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            .size

    private fun copySelection(body: SemanticsNodeInteraction): String {
        val clipboard =
            requireNotNull(RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java))
        compose.runOnIdle { clipboard.clearPrimaryClip() }
        body.performKeyInput {
            keyDown(Key.CtrlLeft)
            pressKey(Key.C)
            keyUp(Key.CtrlLeft)
        }
        return compose.runOnIdle {
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString()
                .orEmpty()
        }
    }

    private companion object {
        const val BODY = "两段 AVC 测试画面"
    }
}
