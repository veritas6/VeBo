package com.weiboreopen.app.media

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon

private const val DISABLED_ALPHA = 0.36f
private val quickSpeeds = listOf(1f, 1.25f, 1.5f, 2f)

internal fun nextVideoSpeed(current: Float): Float = quickSpeeds.firstOrNull { it > current } ?: quickSpeeds.first()

@Composable
internal fun PlayerButton(
    glyph: SocialGlyph,
    onClick: () -> Unit,
    label: String = glyph.label,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    Box(
        Modifier
            .size(if (primary) 56.dp else 48.dp)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .clip(CircleShape)
            .semantics { contentDescription = label }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (glyph == SocialGlyph.Pause) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(2) { Box(Modifier.size(6.dp, 24.dp).background(Color.White, RoundedCornerShape(1.dp))) }
            }
        } else {
            SocialIcon(glyph, Color.White, Modifier.size(if (primary) 36.dp else 28.dp), filled = primary)
        }
    }
}

@Composable
internal fun SpeedButton(
    speed: Float,
    boosting: Boolean,
    onClick: () -> Unit,
) {
    val label = if (boosting) "2×" else "${speed.toString().removeSuffix(".0")}×"
    Box(
        Modifier
            .size(64.dp, 52.dp)
            .testTag("videoSpeed")
            .clip(CircleShape)
            .boostRing(boosting)
            .semantics { contentDescription = "倍速 $label" }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

private const val MORE_ROTATION = 90f
private const val MORE_SHRINK = 0.16f

@Composable
internal fun Modifier.moreMotion(open: Boolean): Modifier {
    val progress by animateFloatAsState(if (open && !rememberReducedMotion()) 1f else 0f, label = "视频更多")
    return graphicsLayer {
        rotationZ = MORE_ROTATION * progress
        scaleX = 1f - MORE_SHRINK * progress
        scaleY = scaleX
    }
}
