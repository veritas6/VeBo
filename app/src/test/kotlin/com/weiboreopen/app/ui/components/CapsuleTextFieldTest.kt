package com.weiboreopen.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.WeiboColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class CapsuleTextFieldTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun tallInputKeepsTheEndRadiusOfASingleRow() {
        fun radius(
            height: Float,
            multiline: Boolean,
        ): Float {
            val shape = capsuleInputShape(multiline)
            val outline = shape.createOutline(Size(240f, height), LayoutDirection.Ltr, Density(1f))
            return (outline as Outline.Rounded).roundRect.topLeftCornerRadius.x
        }
        assertEquals(24f, radius(48f, false), 0f)
        assertEquals(24f, radius(48f, true), 0f)
        assertEquals(24f, radius(180f, true), 0f)
    }

    @Test
    fun errorWinsOverFocusAndIdleHasNoOutline() {
        for (colors in listOf(WeiboColors.Light, WeiboColors.Dark)) {
            assertNull(capsuleOutlineColor(colors, focused = false, isError = false))
            assertEquals(colors.danger, capsuleOutlineColor(colors, focused = true, isError = true))
            assertEquals(colors.danger, capsuleOutlineColor(colors, focused = false, isError = true))
            val focusColor = requireNotNull(capsuleOutlineColor(colors, focused = true, isError = false))
            assertTrue(contrastRatio(focusColor, colors.surfaceElevated) >= 3f)
        }
    }

    @Test
    fun multilineBackupGrowsWithoutLosingFocusOrTheErrorDescription() {
        var raw by mutableStateOf("")
        var error by mutableStateOf<String?>(null)
        compose.setContent {
            MaterialTheme {
                CapsuleTextField(
                    value = raw,
                    onValueChange = {
                        raw = it
                        error = null
                    },
                    label = "JSON 备份",
                    errorMessage = error,
                    lines = 3..6,
                )
            }
        }
        val field = compose.onNodeWithContentDescription("JSON 备份")
        field.assertHeightIsAtLeast(48.dp)
        val initialHeight = field.fetchSemanticsNode().boundsInRoot.height
        val text = "一\n二\n三\n四\n五"
        field.performTextInput(text)
        field.assertTextContains(text)
        assertTrue(field.fetchSemanticsNode().boundsInRoot.height > initialHeight)
        compose.runOnIdle { error = "备份格式无效" }
        field.assertIsFocused().assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "备份格式无效"))
        field.performTextReplacement("[]")
        field.assertIsFocused().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        field.assertTextContains("[]")
    }
}
