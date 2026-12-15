package com.weiboreopen.app.design

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

private const val DISSOLVE_MILLIS = 240

@Composable
internal fun Modifier.dissolveOnRemoval(
    onStart: () -> Unit,
    onFinished: () -> Unit,
): Modifier {
    val reduced = rememberReducedMotion()
    val progress = remember { Animatable(0f) }
    val complete by rememberUpdatedState(onFinished)
    LaunchedEffect(progress) {
        onStart()
        val spec = if (reduced) Motion.fadeOrReduced(true) else tween(DISSOLVE_MILLIS, easing = FastOutSlowInEasing)
        progress.animateTo(1f, spec)
        complete()
    }
    return dissolveEffect(progress.value, reduced)
}

/** Apply to the full item that is leaving the list. Progress 0 keeps its normal drawing path. */
@Composable
fun Modifier.dissolveEffect(
    progress: Float,
    reducedMotion: Boolean = rememberReducedMotion(),
): Modifier {
    if (progress <= 0f || progress.isNaN()) return this
    val fraction = progress.coerceAtMost(1f)
    val canUseShader = !LocalInspectionMode.current && LocalView.current.isHardwareAccelerated
    return if (reducedMotion || fraction == 1f || !canUseShader) {
        graphicsLayer { alpha = 1f - fraction }
    } else {
        dissolveShaderLayer(fraction)
    }
}

@Composable
private fun Modifier.dissolveShaderLayer(fraction: Float): Modifier {
    val grain = with(LocalDensity.current) { GrainSize.toPx() }
    val shader = remember { runCatching { RuntimeShader(DISSOLVE_SHADER) }.getOrNull() }
    return graphicsLayer {
        val effect = shader?.createEffect(fraction, grain)
        renderEffect = effect?.asComposeRenderEffect()
        alpha = if (effect == null) 1f - fraction else 1f
    }
}

private fun RuntimeShader.createEffect(
    progress: Float,
    grain: Float,
): RenderEffect? =
    runCatching {
        setFloatUniform("progress", progress)
        setFloatUniform("grain", grain)
        RenderEffect.createRuntimeShaderEffect(this, "content")
    }.getOrNull()

private val GrainSize = 2.dp

private const val DISSOLVE_SHADER = """
    uniform shader content;
    uniform float progress;
    uniform float grain;

    float noise(float2 cell) {
        float3 hash = fract(float3(cell.xyx) * 0.1031);
        hash += dot(hash, hash.yzx + 33.33);
        return fract((hash.x + hash.y) * hash.z);
    }

    half4 main(float2 position) {
        float2 cell = floor(position / grain);
        float threshold = noise(cell);
        float cutoff = progress * 1.16 - 0.08;
        float coverage = smoothstep(cutoff - 0.08, cutoff + 0.08, threshold);
        float opacity = 1.0 - smoothstep(0.72, 1.0, progress);
        return content.eval(position) * half(coverage * opacity);
    }
"""
