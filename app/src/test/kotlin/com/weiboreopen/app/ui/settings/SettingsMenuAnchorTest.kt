package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.weiboreopen.core.MediaReadingPreferences
import com.weiboreopen.core.VideoQualityPreference
import com.weiboreopen.core.engine.FeedSortOrder
import org.junit.Assert.assertEquals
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
class SettingsMenuAnchorTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    @Config(qualifiers = "w320dp-h720dp-mdpi")
    fun narrowWindowWithLargeTextAnchorsMenusAtRowEnd() {
        checkSettingsMenus(fontScale = 1.5f)
    }

    @Test
    @Config(qualifiers = "w840dp-h1200dp-mdpi")
    fun wideWindowAnchorsMenusAtRowEnd() {
        checkSettingsMenus(fontScale = 1f)
    }

    private fun checkSettingsMenus(fontScale: Float) {
        val actions = mutableListOf<SettingsAction>()
        var media = MediaReadingPreferences()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MaterialTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        ReadingSettings(SettingsUiState(), { actions.add(it) })
                        VideoPlaybackSettings(media, { update -> media = update(media) })
                    }
                }
            }
        }
        chooseFromRow("默认阅读顺序", "正序 · 从新到旧")
        chooseFromRow("写微博按钮", "左侧")
        chooseFromRow("热门入口", "隐藏")
        chooseFromRow("视频画质", "优先清晰")
        assertEquals(
            listOf(
                SettingsAction.ChangeSortOrder(FeedSortOrder.NewestFirst),
                SettingsAction.SetFabOnLeft(true),
                SettingsAction.SetHotTabHidden(true),
            ),
            actions,
        )
        assertEquals(VideoQualityPreference.Clear, media.videoQuality)
    }

    private fun chooseFromRow(
        label: String,
        option: String,
    ) {
        val row = compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        row.performTouchInput { click(percentOffset(0.1f, 0.5f)) }
        val item = compose.onNode(hasText(option) and hasAnyAncestor(isPopup())).assertIsDisplayed()
        // Popup 有独立窗口，行与锚点的坐标都从主窗口读取。
        val bounds = row.fetchSemanticsNode().boundsInWindow
        val anchor = compose.onNodeWithTag("settings-menu-anchor-$label", useUnmergedTree = true)
        anchor.assertWidthIsEqualTo(1.dp).assertHeightIsEqualTo(1.dp)
        val position = anchor.fetchSemanticsNode().boundsInWindow
        assertEquals(label, bounds.right, position.right, 0f)
        assertEquals(label, bounds.bottom, position.bottom, 0f)
        assertTrue(label, item.fetchSemanticsNode().size.width <= bounds.width)
        item.performClick()
        compose.onNode(isPopup()).assertDoesNotExist()
    }
}
