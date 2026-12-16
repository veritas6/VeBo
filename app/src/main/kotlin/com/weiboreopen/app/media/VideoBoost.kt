package com.weiboreopen.app.media

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.rememberReducedMotion

private const val PULSE_MS = 480
private val RingColor = Color(0xFF36E3FF)
private val RingBackground = Color(0xA6000000)

@Composable
internal fun Modifier.boostRing(active: Boolean): Modifier {
    if (!active) return this
    val reduced = rememberReducedMotion()
    val pulse = remember { Animatable(0f) }
    LaunchedEffect(reduced) {
        if (!reduced) pulse.animateTo(1f, tween(PULSE_MS))
    }
    return drawWithContent {
        drawCircle(RingBackground, 18.dp.toPx())
        drawContent()
        drawCircle(RingColor, 18.dp.toPx(), style = Stroke(2.dp.toPx()))
        if (!reduced) {
            val radius = 18.dp.toPx() + 5.dp.toPx() * pulse.value
            drawCircle(RingColor, radius, alpha = 1f - pulse.value, style = Stroke(2.dp.toPx()))
        }
    }
}
