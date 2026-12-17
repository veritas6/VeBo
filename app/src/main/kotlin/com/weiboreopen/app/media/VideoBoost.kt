package com.weiboreopen.app.media

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.rememberReducedMotion

private const val RISE_DURATION = 1000
private const val HALF_CYCLE = 2000
private const val RELEASE_DURATION = 320
private const val LIGHT_OFFSET = 0.5f
private const val SHADOW_ALPHA = 0.4f
private const val CAMERA = 172f
private const val LIFT = 24f
private const val PEAK = 29f
private val LensColors = listOf(Color(0xFF6294AB), Color(0xFF214052), Color(0xF5081828), Color(0xFF44819B))
private val RimColors = listOf(Color.White, Color(0x606BBCD4), Color(0xB9ACEBFF))

@Composable
internal fun Modifier.boostRing(active: Boolean): Modifier {
    val reduced = rememberReducedMotion()
    val depth = remember { Animatable(0f) }
    LaunchedEffect(active, reduced) {
        when {
            reduced -> depth.snapTo(if (active) LIFT else 0f)
            !active -> depth.animateTo(0f, tween(RELEASE_DURATION))
            else -> {
                depth.animateTo(LIFT, tween(RISE_DURATION))
                depth.animateTo(PEAK, infiniteRepeatable(tween(HALF_CYCLE), RepeatMode.Reverse))
            }
        }
    }
    return drawWithContent {
        val z = depth.value
        if (z > 0f) {
            val alpha = (z / LIFT).coerceAtMost(1f)
            val radius = 19.5.dp.toPx() * CAMERA / (CAMERA - z)
            val light = center - Offset(radius, radius) * LIGHT_OFFSET
            drawCircle(Color.Black, radius, center + Offset(0f, 2.dp.toPx() * alpha), alpha * SHADOW_ALPHA)
            drawCircle(Brush.radialGradient(LensColors, light, radius * 2f), radius, alpha = alpha)
            drawCircle(
                Brush.verticalGradient(RimColors, center.y - radius, center.y + radius),
                radius,
                alpha = alpha,
                style = Stroke(1.dp.toPx()),
            )
        }
        drawContent()
    }
}
