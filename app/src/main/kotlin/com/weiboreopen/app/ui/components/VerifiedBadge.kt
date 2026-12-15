package com.weiboreopen.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.R
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboPalette
import com.weiboreopen.app.design.colors

private val organizationVerificationTypes = 1..7
private val badgeSize = 16.dp
private const val V_HALF_WIDTH_FRACTION = 0.219f
private const val V_HALF_HEIGHT_FRACTION = 0.203f
private const val V_STROKE_FRACTION = 0.109f

private enum class VerificationBadge(
    val label: String,
) {
    Personal("个人认证"),
    Organization("机构认证"),
    Generic("已认证"),
    ;

    companion object {
        fun fromType(verificationType: Int?): VerificationBadge =
            when (verificationType) {
                0 -> Personal
                in organizationVerificationTypes -> Organization
                else -> Generic
            }
    }
}

@Composable
internal fun VerifiedBadge(
    verified: Boolean,
    modifier: Modifier = Modifier,
    verificationType: Int? = null,
) {
    if (!verified || !LocalReaderStyle.current.feedReading.showVerified) return
    val colors = LocalWeiboColors.current
    val badge = VerificationBadge.fromType(verificationType)
    val iconModifier = modifier.size(badgeSize)
    when (badge) {
        VerificationBadge.Generic ->
            Icon(painterResource(R.drawable.ic_verified), badge.label, iconModifier, tint = colors.accent)
        VerificationBadge.Personal -> VerifiedV(badge, colors.favoriteActive, colors.surface, iconModifier)
        VerificationBadge.Organization ->
            VerifiedV(badge, WeiboPalette.Blue.colors(colors.isDark).accent, colors.surface, iconModifier)
    }
}

@Composable
private fun VerifiedV(
    badge: VerificationBadge,
    background: Color,
    foreground: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.semantics { contentDescription = badge.label }) {
        val diameter = size.minDimension
        val halfMarkWidth = diameter * V_HALF_WIDTH_FRACTION
        val halfMarkHeight = diameter * V_HALF_HEIGHT_FRACTION
        val top = center.y - halfMarkHeight
        val tipY = center.y + halfMarkHeight
        val strokeWidth = diameter * V_STROKE_FRACTION
        val mark =
            Path().apply {
                moveTo(center.x - halfMarkWidth, top)
                lineTo(center.x, tipY)
                lineTo(center.x + halfMarkWidth, top)
            }
        drawCircle(background)
        drawPath(mark, foreground, style = Stroke(width = strokeWidth))
    }
}
