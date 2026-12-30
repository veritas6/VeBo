package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModelProvider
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchReturnPositionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var model: WeiboAppViewModel

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        compose.runOnIdle {
            model =
                ViewModelProvider(
                    compose.activity,
                    ViewModelProvider.AndroidViewModelFactory(app),
                )[WeiboAppViewModel::class.java]
            model.initialize(true, true)
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready)
        val source = requireNotNull(model.source.value)
        val state = model.state.value
        compose.setContent {
            MaterialTheme { WeiboApp(model, source, state) }
        }
    }

    @After
    fun cleanup() {
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
    }

    @Test
    fun submittedSearchSurvivesReturningFromDetail() = verifyReturn(nested = false)

    @Test
    fun submittedSearchSurvivesNestedTopicSearchAndDetail() = verifyReturn(nested = true)

    private fun verifyReturn(nested: Boolean) {
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("搜索").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("搜索").performClick()
        val input = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetText))
        input.performTextReplacement("AVC")
        input.performImeAction()
        val text = "两段 AVC 测试画面"
        compose.awaitText(text, substring = true, timeoutMillis = 8_000)
        val row = compose.onNodeWithText(text, substring = true)
        val y = row.fetchSemanticsNode().boundsInRoot.top
        openResultBody()
        compose.awaitText("微博正文", substring = true, timeoutMillis = 8_000)
        if (nested) {
            compose.awaitText(text, substring = true, timeoutMillis = 8_000)
            val candidates = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true)
            val bodies = candidates.fetchSemanticsNodes()
            val visible = compose.onNodeWithText(text, substring = true).fetchSemanticsNode().boundsInRoot
            val detailIndex = bodies.indices.minBy { (bodies[it].boundsInRoot.center - visible.center).getDistance() }
            val body = candidates[detailIndex]
            val layouts = mutableListOf<TextLayoutResult>()
            body.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            val offset =
                layout.layoutInput.text.text
                    .indexOf("视频样本")
            check(offset >= 0) { "Detail body is missing its fixture topic" }
            val point = layout.getBoundingBox(offset + 1).center
            body.performTouchInput { click(point) }
            compose.awaitText("视频样本", substring = true, timeoutMillis = 8_000)
            val nestedInput = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetText))
            nestedInput.performTextReplacement("九宫格")
            nestedInput.performImeAction()
            compose.awaitText("九宫格的离线样本", substring = true, timeoutMillis = 8_000)
            compose.onNodeWithContentDescription("返回").performClick()
            compose.awaitText("微博正文", substring = true, timeoutMillis = 8_000)
        }
        compose.onNodeWithContentDescription("返回").performClick()
        compose.awaitText(text, substring = true, timeoutMillis = 8_000)
        compose.onNodeWithText("AVC").assertExists()
        assertEquals(y, row.fetchSemanticsNode().boundsInRoot.top, 2f)
        input.assertIsNotFocused()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithContentDescription("搜索").performClick()
        compose.onNodeWithText(text, substring = true).assertDoesNotExist()
        input.assertIsNotFocused()
        input.performTextReplacement("九宫格")
        input.performImeAction()
        compose.awaitText("九宫格的离线样本", substring = true, timeoutMillis = 8_000)
    }

    private fun openResultBody() {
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
    }
}
