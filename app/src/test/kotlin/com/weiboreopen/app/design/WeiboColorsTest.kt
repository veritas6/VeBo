package com.weiboreopen.app.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.weiboreopen.app.ui.discover.hotBadgeColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WeiboColorsTest {
    @Test
    fun unifiedLightAndDarkThemesStayDistinctAndIndependentOfStoredPalette() {
        for (palette in WeiboPalette.entries) {
            assertEquals(palette, WeiboPalette.fromStored(palette.name))
            assertEquals(WeiboColors.Light, palette.colors(false))
            assertEquals(WeiboColors.Dark, palette.colors(true))
            assertTrue(palette.colors(true).isDark)
            assertTrue(!palette.colors(false).isDark)
        }
        assertTrue(WeiboColors.Light.background.toArgb() != WeiboColors.Dark.background.toArgb())
        assertTrue(WeiboColors.Light.accent.toArgb() != WeiboColors.Dark.accent.toArgb())
        assertEquals(WeiboPalette.Blue, WeiboPalette.fromStored(null))
        assertEquals(WeiboPalette.Blue, WeiboPalette.fromStored("unknown"))
    }

    @Test
    fun lightAndLowGlareDarkPalettesKeepReadingTextAndControlsLegible() {
        for (colors in listOf(WeiboColors.Light, WeiboColors.Dark)) {
            assertContrast(colors.textPrimary, colors.background, 12f)
            assertContrast(colors.textSecondary, colors.background, 5.5f)
            assertContrast(colors.textSecondary, colors.surfaceElevated, 4.5f)
            for (background in listOf(colors.background, colors.surface, colors.surfaceElevated)) {
                assertContrast(colors.textPrimary, background, 4.5f)
                assertContrast(colors.textSecondary, background, 4.5f)
                assertContrast(colors.textTertiary, background, 4.5f)
                assertContrast(
                    colors.textPrimary.copy(alpha = READ_CONTENT_ALPHA).compositeOver(background),
                    background,
                    7f,
                )
                assertContrast(
                    colors.textSecondary.copy(alpha = READ_CONTENT_ALPHA).compositeOver(background),
                    background,
                    4.5f,
                )
            }
            assertContrast(colors.borderStrong, colors.background, 3.2f)
            assertContrast(colors.borderStrong, colors.surface, 3f)
            assertContrast(colors.borderStrong, colors.surfaceElevated, 3f)
            assertContrast(colors.likeActive, colors.surface, 4.5f)
            assertContrast(colors.favoriteActive, colors.surface, 4.5f)
            assertContrast(colors.danger, colors.surface, 4.5f)
            assertContrast(colors.onAccent, colors.accent, 4.5f)
            assertContrast(colors.onDanger, colors.danger, 4.5f)
            assertContrast(colors.accent, colors.accentSurface, 4.5f)
            assertTrue("Floating dock surface should stay legible over media", colors.glassSurface.alpha >= 0.90f)
            assertTrue("Glass sheet surface should stay legible over media", colors.glassSheet.alpha >= 0.95f)
        }
        assertContrast(WeiboColors.Dark.textTertiary, WeiboColors.Dark.background, 5.1f)
    }

    @Test
    fun hotBadgesMeetNormalTextContrastOnBothTopicSurfaces() {
        for (colors in listOf(WeiboColors.Light, WeiboColors.Dark)) {
            for (label in listOf("热", "新", "沸")) {
                assertContrast(colors.hotBadgeColor(label), colors.surface, 4.5f)
            }
        }
    }

    @Test
    fun counterStylesUseTabularNumbers() {
        assertEquals("tnum", WeiboTypography.tabularCaption.fontFeatureSettings)
        assertEquals("tnum", WeiboTypography.tabularLabel.fontFeatureSettings)
        assertEquals(WeiboTypography.caption.fontSize, WeiboTypography.tabularCaption.fontSize)
        assertEquals(WeiboTypography.labelMedium.fontSize, WeiboTypography.tabularLabel.fontSize)
    }

    private fun assertContrast(
        foreground: Color,
        background: Color,
        minimum: Float,
    ) {
        val lighter = maxOf(foreground.luminance(), background.luminance())
        val darker = minOf(foreground.luminance(), background.luminance())
        val ratio = (lighter + WCAG_LUMINANCE_OFFSET) / (darker + WCAG_LUMINANCE_OFFSET)
        assertTrue("$foreground on $background yields $ratio, expected at least $minimum", ratio >= minimum)
    }

    private companion object {
        const val WCAG_LUMINANCE_OFFSET = 0.05f
    }
}
