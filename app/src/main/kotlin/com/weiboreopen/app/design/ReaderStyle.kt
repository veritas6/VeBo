package com.weiboreopen.app.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.text.TextStyle
import com.weiboreopen.app.Appearance
import com.weiboreopen.core.FeedReadingPreferences
import com.weiboreopen.core.FontScale
import com.weiboreopen.core.LineSpacing
import com.weiboreopen.core.MediaReadingPreferences
import com.weiboreopen.core.ReaderPreferences

@Composable
internal fun Appearance.isDark(): Boolean =
    when (this) {
        Appearance.System -> isSystemInDarkTheme()
        Appearance.Light -> false
        Appearance.Dark -> true
    }

@Composable
internal fun rememberReaderStyle(prefs: ReaderPreferences): ReaderStyle =
    remember(prefs) {
        ReaderStyle(prefs.fontScale, prefs.lineSpacing, prefs.longPressToLike, prefs.mediaReading, prefs.feedReading)
    }

@Immutable
data class ReaderStyle(
    val fontScale: FontScale = FontScale.Normal,
    val lineSpacing: LineSpacing = LineSpacing.Normal,
    val longPressToLike: Boolean = false,
    val mediaReading: MediaReadingPreferences = MediaReadingPreferences(),
    val feedReading: FeedReadingPreferences = FeedReadingPreferences(),
)

val LocalReaderStyle = staticCompositionLocalOf { ReaderStyle() }

fun ReaderStyle.scaledBodyPrimary(): TextStyle = scaleBody(WeiboTypography.bodyPrimary)

fun ReaderStyle.scaledBodySecondary(): TextStyle = scaleBody(WeiboTypography.bodySecondary)

private fun ReaderStyle.scaleBody(style: TextStyle): TextStyle =
    style.copy(
        fontSize = style.fontSize * fontScale.multiplier,
        lineHeight = style.lineHeight * fontScale.multiplier * lineSpacing.multiplier,
    )

private const val THUMBNAIL_RGB_SCALE = 0.86f

fun oledThumbnailDimColorFilter(darkTheme: Boolean): ColorFilter? =
    if (darkTheme) {
        ColorFilter.colorMatrix(
            ColorMatrix().apply {
                setToScale(THUMBNAIL_RGB_SCALE, THUMBNAIL_RGB_SCALE, THUMBNAIL_RGB_SCALE, 1f)
            },
        )
    } else {
        null
    }
