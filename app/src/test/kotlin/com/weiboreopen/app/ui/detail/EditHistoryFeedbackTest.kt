package com.weiboreopen.app.ui.detail

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditHistoryFeedbackTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun failedHistoryOffersDirectRetryAndOnlySuccessfulEmptyResponseShowsEmptyState() {
        val error = mutableStateOf<String?>("暂时无法读取编辑记录")
        compose.setContent {
            MaterialTheme {
                EditHistoryDialog(emptyList(), false, {}, error.value, { error.value = null })
            }
        }
        compose.onNodeWithText("暂时无法读取编辑记录").assertIsDisplayed()
        compose.onNodeWithText("还没有编辑记录").assertDoesNotExist()
        compose.onNodeWithText("重试").performClick()
        compose.onNodeWithText("暂时无法读取编辑记录").assertDoesNotExist()
        compose.onNodeWithText("还没有编辑记录").assertIsDisplayed()
    }
}
