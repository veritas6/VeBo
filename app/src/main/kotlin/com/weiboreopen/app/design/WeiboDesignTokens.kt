package com.weiboreopen.app.design

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
data class WeiboColors(
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfacePressed: Color,
    val borderSubtle: Color,
    val borderStrong: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val accentSurface: Color,
    val likeActive: Color,
    val favoriteActive: Color,
    val danger: Color,
    val success: Color,
) {
    val isDark: Boolean get() = background.luminance() < LUMINANCE_MIDPOINT
    internal val onAccent: Color get() = accent.contrastingForeground()
    internal val onDanger: Color get() = danger.contrastingForeground()
    internal val glassSurface: Color
        get() = if (isDark) Color(0xFF1B2028).copy(alpha = 0.92f) else Color(0xFFFDFEFF).copy(alpha = 0.93f)
    internal val glassBorder: Color
        get() = if (isDark) Color.White.copy(alpha = 0.14f) else Color(0xFF0F1419).copy(alpha = 0.10f)
    internal val glassSheenTop: Color
        get() = if (isDark) Color.White.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.35f)
    internal val glassSheet: Color
        get() = if (isDark) Color(0xFF181C22).copy(alpha = 0.97f) else Color(0xFFFFFFFF).copy(alpha = 0.97f)

    companion object {
        val Light =
            WeiboColors(
                background = Color.White,
                surface = Color.White,
                surfaceElevated = Color(0xFFF4F6F8),
                surfacePressed = Color(0xFFE9EEF2),
                borderSubtle = Color(0xFFEAEFF3),
                borderStrong = Color(0xFF6E7C87),
                textPrimary = Color(0xFF0F1419),
                textSecondary = Color(0xFF4B5B67),
                textTertiary = Color(0xFF556571),
                accent = Color(0xFF0B68CE),
                accentSurface = Color(0xFFEDF5FE),
                likeActive = Color(0xFFD91B5C),
                favoriteActive = Color(0xFF9A5D00),
                danger = Color(0xFFC42127),
                success = Color(0xFF147A42),
            )

        val Dark =
            WeiboColors(
                background = Color(0xFF111317),
                surface = Color(0xFF111317),
                surfaceElevated = Color(0xFF1A1E24),
                surfacePressed = Color(0xFF232830),
                borderSubtle = Color(0xFF252A33),
                borderStrong = Color(0xFF7C8592),
                textPrimary = Color(0xFFDCE0E5),
                textSecondary = Color(0xFF8F99A6),
                textTertiary = Color(0xFF8A94A1),
                accent = Color(0xFF55ACFF),
                accentSurface = Color(0xFF172638),
                likeActive = Color(0xFFFF6B93),
                favoriteActive = Color(0xFFF5B942),
                danger = Color(0xFFF87171),
                success = Color(0xFF3AD278),
            )
    }
}

private const val LUMINANCE_MIDPOINT = 0.179f

private fun Color.contrastingForeground(): Color = if (luminance() > LUMINANCE_MIDPOINT) Color.Black else Color.White

enum class WeiboPalette(
    val label: String,
) {
    Neutral("纯中性"),
    Blue("经典蓝"),
    Warm("暖纸灰"),
    ;

    companion object {
        fun fromStored(value: String?): WeiboPalette = entries.firstOrNull { it.name == value } ?: Blue
    }
}

fun WeiboPalette.colors(dark: Boolean): WeiboColors = if (dark) WeiboColors.Dark else WeiboColors.Light

internal const val READ_CONTENT_ALPHA = 0.94f

object WeiboTypography {
    val titleLarge = systemText(21.sp, 28.sp, FontWeight.Bold, letterSpacing = (-0.35).sp)
    val titleMedium = systemText(17.5.sp, 24.sp, FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    val bodyPrimary = systemText(15.sp, 22.5.sp, FontWeight.Normal)
    val bodySecondary = systemText(14.5.sp, 21.5.sp, FontWeight.Normal)
    val labelMedium = systemText(13.5.sp, 18.sp, FontWeight.Medium)
    val caption = systemText(12.5.sp, 16.5.sp, FontWeight.Normal)
    val tabularCaption = caption.copy(fontFeatureSettings = "tnum")
    val actionLabel = bodyPrimary.copy(fontWeight = FontWeight.SemiBold)
    val controlLabel = bodyPrimary.copy(fontWeight = FontWeight.Medium)
    val tabularLabel = labelMedium.copy(fontFeatureSettings = "tnum")
}

private val CleanLineHeightStyle =
    LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
    )

@Suppress("DEPRECATION")
private fun systemText(
    size: TextUnit,
    height: TextUnit,
    weight: FontWeight = FontWeight.Normal,
    letterSpacing: TextUnit = TextUnit.Unspecified,
) = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontSize = size,
    lineHeight = height,
    fontWeight = weight,
    letterSpacing = letterSpacing,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = CleanLineHeightStyle,
)

object WeiboSpacing {
    val xSmall = 4.dp
    val small = 8.dp
    val medium = 12.dp
    val large = 16.dp
    val xLarge = 24.dp
    val listHorizontal = medium
    val listVertical = 10.dp
    val avatarGap = 10.dp
    val minTouchTarget = 48.dp
    internal val menuRow = 52.dp
    val readingWidth = 680.dp
}

object WeiboRadius {
    val thumbnail = 3.dp
    val thumbnailShape = RoundedCornerShape(thumbnail)
    val media = 8.dp
    val control = 10.dp
    val panel = 12.dp
    val quote = control
    val sheet = 18.dp
    val capsule = 999.dp
}

val LocalWeiboColors = staticCompositionLocalOf { WeiboColors.Light }

private val DesignTypography =
    Typography(
        titleLarge = WeiboTypography.titleLarge,
        titleMedium = WeiboTypography.titleMedium,
        bodyLarge = WeiboTypography.bodyPrimary,
        bodyMedium = WeiboTypography.bodySecondary,
        bodySmall = WeiboTypography.caption,
        labelMedium = WeiboTypography.labelMedium,
    )

private val DesignShapes =
    Shapes(
        extraSmall = RoundedCornerShape(WeiboRadius.media),
        small = RoundedCornerShape(WeiboRadius.media),
        medium = RoundedCornerShape(WeiboRadius.control),
        large = RoundedCornerShape(WeiboRadius.sheet),
        extraLarge = RoundedCornerShape(WeiboRadius.sheet),
    )

@Composable
fun WeiboDesignTheme(
    darkTheme: Boolean,
    palette: WeiboPalette = WeiboPalette.Blue,
    content: @Composable () -> Unit,
) {
    val colors = palette.colors(darkTheme)
    val colorScheme = androidx.compose.runtime.remember(colors, darkTheme) { colors.toMaterialColors(darkTheme) }
    val reducedMotion = observeReducedMotion()
    CompositionLocalProvider(LocalWeiboColors provides colors, LocalReducedMotion provides reducedMotion) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = DesignTypography,
            shapes = DesignShapes,
            content = content,
        )
    }
}

private fun WeiboColors.toMaterialColors(darkTheme: Boolean) =
    (if (darkTheme) darkColorScheme() else lightColorScheme()).copy(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = accentSurface,
        onPrimaryContainer = textPrimary,
        secondary = textSecondary,
        onSecondary = textSecondary.contrastingForeground(),
        secondaryContainer = accentSurface,
        onSecondaryContainer = textPrimary,
        tertiary = success,
        onTertiary = success.contrastingForeground(),
        tertiaryContainer = surfaceElevated,
        onTertiaryContainer = textPrimary,
        background = background,
        onBackground = textPrimary,
        surface = surface,
        onSurface = textPrimary,
        surfaceVariant = surfaceElevated,
        onSurfaceVariant = textSecondary,
        surfaceTint = Color.Transparent,
        surfaceDim = background,
        surfaceBright = surface,
        surfaceContainerLowest = background,
        surfaceContainerLow = surface,
        surfaceContainer = surfaceElevated,
        surfaceContainerHigh = surfaceElevated,
        surfaceContainerHighest = surfacePressed,
        outline = borderStrong,
        outlineVariant = borderSubtle,
        error = danger,
        onError = onDanger,
        errorContainer = surfaceElevated,
        onErrorContainer = textPrimary,
        inverseSurface = textPrimary,
        inverseOnSurface = background,
        inversePrimary = if (darkTheme) WeiboColors.Light.accent else WeiboColors.Dark.accent,
    )
