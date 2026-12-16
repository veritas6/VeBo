package com.weiboreopen.app.ui.discover

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.rememberReducedMotion

@Composable
internal fun Modifier.searchReveal(): Modifier {
    if (rememberReducedMotion()) return this
    val progress = remember { Animatable(0f) }
    val path = remember { Path() }
    LaunchedEffect(progress) { progress.animateTo(1f, Motion.Standard.spec()) }
    return drawWithContent {
        if (progress.value >= 1f) {
            drawContent()
        } else {
            val inset = 28.dp.toPx()
            val origin = Offset(size.width - inset, inset)
            val radius = 24.dp.toPx() + progress.value * Offset(size.width, size.height).getDistance()
            path.reset()
            path.addOval(Rect(origin, radius))
            clipPath(path) { this@drawWithContent.drawContent() }
        }
    }
}
