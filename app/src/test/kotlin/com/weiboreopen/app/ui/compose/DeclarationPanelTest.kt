package com.weiboreopen.app.ui.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.weiboreopen.core.ContentDeclaration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeclarationPanelTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun optionalWarningDoesNotReplaceMainDeclarationAndCancelDoesNotCommit() {
        var state by mutableStateOf(ComposeUiState(text = "保留正文"))
        compose.setContent {
            MaterialTheme { ComposeVisibilityControl(state, false, ComposeSheetActions({ state = it }, {}, {})) }
        }
        compose.onNodeWithText("内容声明").performClick()
        compose.onNodeWithText("含AI生成内容").performScrollTo().performClick()
        val warning = compose.onNodeWithText("内容可能引人不适，请谨慎观看")
        warning.performScrollTo().performClick()
        compose.onNodeWithContentDescription("关闭").performClick()
        compose.runOnIdle {
            assertEquals(ContentDeclaration.Unselected, state.declaration)
            assertFalse(state.contentWarning)
            assertTrue(state.canSubmit)
        }
        compose.onNodeWithText("内容声明").performClick()
        compose.onNodeWithText("含AI生成内容").performScrollTo().performClick()
        warning.performScrollTo().performClick()
        compose.onNodeWithText("确定").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(ContentDeclaration.AiGenerated, state.declaration)
            assertTrue(state.contentWarning)
            assertFalse(state.canSubmit)
        }
        compose.onNodeWithText("AI 内容声明 · 提醒").performClick()
        compose.onNodeWithText("含AI生成内容").performScrollTo().assertIsSelected()
        warning.performScrollTo().assertIsOn()
        compose.onNodeWithText("内容无需标注").performScrollTo().performClick()
        compose.onNodeWithText("确定").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(ContentDeclaration.NoLabel, state.declaration)
            assertTrue(state.contentWarning)
            assertFalse(state.canSubmit)
            assertEquals("保留正文", state.text)
        }
    }

    @Test
    fun unknownDeclarationCannotBeDismissedAsAnUnselectedValue() {
        var state by mutableStateOf(ComposeUiState(text = "未知", declaration = ContentDeclaration.Unrecognized))
        compose.setContent {
            MaterialTheme { ComposeVisibilityControl(state, false, ComposeSheetActions({ state = it }, {}, {})) }
        }
        compose.onNodeWithText("声明待确认").performClick()
        compose.onNodeWithText("清除选择（未选）").assertDoesNotExist()
        compose.onNodeWithText("确定").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("关闭").performClick()
        compose.runOnIdle {
            assertEquals(ContentDeclaration.Unrecognized, state.declaration)
            assertFalse(state.canSubmit)
        }
        compose.onNodeWithText("声明待确认").performClick()
        compose.onNodeWithText("内容为转载").performScrollTo().performClick()
        compose.onNodeWithText("确定").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(ContentDeclaration.Reposted, state.declaration)
            assertFalse(state.canSubmit)
        }
    }
}
