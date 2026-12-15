package com.weiboreopen.app.design

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal fun Modifier.tabCenter(
    centers: TabCenters,
    index: Int,
): Modifier = onPlaced { centers.place(index, it.positionInParent().x + it.size.width / 2f) }

@Composable
internal fun Modifier.tabIndicator(
    centers: TabCenters,
    selected: Int,
): Modifier {
    val color = LocalWeiboColors.current.accent
    val position = centers.position(selected) ?: return this
    return drawBehind {
        val width = 22.dp.toPx()
        val height = 2.5.dp.toPx()
        drawRoundRect(
            color,
            topLeft = Offset(position() - width / 2f, size.height - height),
            size = Size(width, height),
            cornerRadius = CornerRadius(height / 2f),
        )
    }
}

@Stable
internal class TabCenters {
    private val centers = mutableStateMapOf<Int, Float>()
    private var draggedCenter by mutableFloatStateOf(0f)
    private var releasedCenter by mutableStateOf<Float?>(null)
    private var dragging by mutableStateOf(false)
    private var releaseSequence by mutableIntStateOf(0)

    fun place(
        index: Int,
        center: Float,
    ) {
        centers[index] = center
    }

    fun drag(
        index: Int,
        fraction: Float,
    ) {
        val start = centers[index] ?: return
        val neighbor = centers[index + if (fraction > 0f) 1 else -1] ?: start
        draggedCenter = start + (neighbor - start) * abs(fraction).coerceAtMost(1f)
        dragging = true
    }

    fun release() {
        if (!dragging) return
        releasedCenter = draggedCenter
        dragging = false
        releaseSequence++
    }

    @Composable
    fun position(selected: Int): (() -> Float)? {
        val reduced = rememberReducedMotion()
        val center = centers[selected] ?: return null
        val animated = remember { Animatable(center) }
        LaunchedEffect(center, reduced, dragging, releaseSequence) {
            animated.updateBounds()
            when {
                reduced -> {
                    releasedCenter = null
                    animated.snapTo(center)
                }
                dragging -> Unit
                else -> {
                    releasedCenter?.let { animated.snapTo(it) }
                    releasedCenter = null
                    animated.updateBounds(
                        upperBound = maxOf(center, animated.value),
                        lowerBound = minOf(center, animated.value),
                    )
                    animated.animateTo(center, Motion.Snappy.spec())
                    animated.updateBounds()
                }
            }
        }
        return {
            when {
                reduced -> center
                dragging -> draggedCenter
                else -> releasedCenter ?: animated.value
            }
        }
    }
}
