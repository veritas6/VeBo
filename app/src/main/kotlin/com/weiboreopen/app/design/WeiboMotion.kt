package com.weiboreopen.app.design

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode

@Immutable
data class WeiboSpring(
    val dampingRatio: Float,
    val stiffness: Float,
) {
    fun <T> spec(): SpringSpec<T> = spring(dampingRatio = dampingRatio, stiffness = stiffness)
}

object Motion {
    val Snappy = WeiboSpring(0.85f, 700f)
    val Standard = WeiboSpring(0.88f, 420f)
    val Expressive = WeiboSpring(0.82f, 320f)
    val Counter = WeiboSpring(0.90f, 520f)
    private const val FADE_FAST_MILLIS = 150
    private const val REDUCED_FADE_MILLIS = 80
    const val RESTING_SCALE = 1f
    const val PRESSED_SCALE = 0.97f
    val FadeFast: TweenSpec<Float> = tween(durationMillis = FADE_FAST_MILLIS, easing = FastOutSlowInEasing)

    fun <T> springOrSnap(
        spring: WeiboSpring,
        reducedMotion: Boolean,
    ): FiniteAnimationSpec<T> = if (reducedMotion) snap() else spring.spec()

    fun fadeOrReduced(reducedMotion: Boolean): TweenSpec<Float> =
        if (reducedMotion) tween(durationMillis = REDUCED_FADE_MILLIS, easing = FastOutSlowInEasing) else FadeFast
}

internal val LocalReducedMotion = compositionLocalOf<Boolean?> { null }

@Composable
fun rememberReducedMotion(): Boolean = LocalReducedMotion.current ?: observeReducedMotion()

internal fun isMotionReduced(animatorDurationScale: Float): Boolean = animatorDurationScale == 0f

@Composable
internal fun observeReducedMotion(): Boolean {
    if (LocalInspectionMode.current) return false

    val resolver = LocalContext.current.contentResolver
    val setting = Settings.Global.ANIMATOR_DURATION_SCALE
    val readScale = { Settings.Global.getFloat(resolver, setting, 1f) }
    var reducedMotion by remember(resolver) { mutableStateOf(isMotionReduced(readScale())) }
    DisposableEffect(resolver) {
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    reducedMotion = isMotionReduced(readScale())
                }
            }
        resolver.registerContentObserver(Settings.Global.getUriFor(setting), false, observer)
        reducedMotion = isMotionReduced(readScale())
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reducedMotion
}
