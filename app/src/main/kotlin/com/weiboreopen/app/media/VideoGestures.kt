package com.weiboreopen.app.media

import android.media.AudioManager
import android.provider.Settings
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.weiboreopen.app.design.findActivity
import kotlin.math.roundToInt

private const val PERCENT = 100
private const val SYSTEM_BRIGHTNESS_MAX = 255f
private const val DEFAULT_BRIGHTNESS = 128
private const val DEFAULT_BRIGHTNESS_FRACTION = 0.5f
private const val HUD_TIME_LENGTH = 5
private const val SECOND_MS = 1000L
private const val LONG_PRESS_BOOST_MS = 350L
private val GestureHudBackground = Color(0xCC141418)

@Composable
internal fun rememberVideoGestures(): VideoGestures {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: view.context.findActivity()?.window
    DisposableEffect(window) {
        onDispose { window?.setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) }
    }
    return remember(window, view) {
        val audio by lazy { view.context.getSystemService(AudioManager::class.java) }
        VideoGestures(
            readBrightness = { window?.currentBrightness() ?: DEFAULT_BRIGHTNESS_FRACTION },
            readVolume = {
                val stream = AudioManager.STREAM_MUSIC
                (audio?.getStreamVolume(stream) ?: 0) to (audio?.getStreamMaxVolume(stream) ?: 0)
            },
            setBrightness = { window?.setBrightness(it) },
            setVolume = { audio?.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) },
        )
    }
}

@Composable
internal fun VideoGestureHud(
    label: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .background(GestureHudBackground, CircleShape)
            .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
    }
}

@Stable
internal class VideoGestures(
    private val readBrightness: () -> Float,
    private val readVolume: () -> Pair<Int, Int>,
    private val setBrightness: (Float) -> Unit,
    private val setVolume: (Int) -> Unit,
) {
    var hud by mutableStateOf<String?>(null)
        private set
    private var axis = VideoGestureAxis.None
    private var startMs = 0L
    private var targetMs = 0L
    private var durationMs = 0L
    private var brightness = 0f
    private var volume = 0
    private var maxVolume = 0
    private var lastBrightness = 0f
    private var lastVolume = 0

    fun begin(
        position: Long,
        duration: Long,
    ) {
        axis = VideoGestureAxis.None
        hud = null
        startMs = position
        targetMs = position
        durationMs = duration
    }

    private fun lock(next: VideoGestureAxis) {
        axis = next
        when (axis) {
            VideoGestureAxis.Brightness -> {
                brightness = readBrightness()
                lastBrightness = brightness
            }
            VideoGestureAxis.Volume -> {
                val (current, maximum) = readVolume()
                volume = current
                maxVolume = maximum
                lastVolume = current
            }
            else -> Unit
        }
    }

    fun update(
        next: VideoGestureAxis,
        total: Offset,
        width: Float,
        height: Float,
    ) {
        if (axis == VideoGestureAxis.None) lock(next)
        hud =
            when (axis) {
                VideoGestureAxis.Seek -> {
                    targetMs = computeSeekPreviewMs(startMs, durationMs, total.x, width)
                    val delta = (targetMs - startMs) / SECOND_MS
                    "${mediaTime(targetMs).padStart(HUD_TIME_LENGTH, '0')} · ${if (delta >= 0) "+" else ""}${delta}s"
                }
                VideoGestureAxis.Brightness -> {
                    val value = clampBrightness(brightness, total.y, height)
                    if (lastBrightness != value) {
                        setBrightness(value)
                        lastBrightness = value
                    }
                    "亮度 ${(value * PERCENT).roundToInt()}%"
                }
                VideoGestureAxis.Volume -> {
                    val value = computeVolumeIndex(volume, maxVolume, total.y, height)
                    if (lastVolume != value) {
                        runCatching { setVolume(value) }.onSuccess { lastVolume = value }
                    }
                    "音量 ${if (maxVolume > 0) value * PERCENT / maxVolume else 0}%"
                }
                VideoGestureAxis.None -> null
            }
    }

    fun beginSpeedBoost() {
        axis = VideoGestureAxis.None
        hud = "2.0× 倍速快进中"
    }

    fun finish(onSeek: (Long) -> Unit) {
        if (axis == VideoGestureAxis.Seek) onSeek(targetMs)
        cancel()
    }

    fun cancel() {
        axis = VideoGestureAxis.None
        hud = null
    }
}

private data class VideoGestureActions(
    val onSeek: (Long) -> Unit,
    val onTap: () -> Unit,
    val onSpeedBoost: (Boolean) -> Unit,
)

private class VideoGestureSession(
    private val downPosition: Offset,
    private val width: Float,
    private val height: Float,
    private val slop: Float,
    private val gestures: VideoGestures,
    private val actions: VideoGestureActions,
) {
    var axis = VideoGestureAxis.None
    var moved = false
    var speedBoosted = false

    val canTriggerBoost: Boolean get() = !moved && !speedBoosted && axis == VideoGestureAxis.None

    fun activateBoost() {
        speedBoosted = true
        gestures.beginSpeedBoost()
        actions.onSpeedBoost(true)
    }

    fun processEvent(
        pointerId: androidx.compose.ui.input.pointer.PointerId,
        event: androidx.compose.ui.input.pointer.PointerEvent?,
    ): Boolean {
        if (event == null) {
            activateBoost()
            return true
        }
        val change = event.changes.firstOrNull { it.id == pointerId }
        val invalid = change == null || change.isConsumed || event.changes.count { it.pressed } > 1
        return if (invalid) false else step(change!!)
    }

    fun step(change: androidx.compose.ui.input.pointer.PointerInputChange): Boolean {
        if (speedBoosted) {
            change.consume()
            return change.pressed
        }
        val delta = change.position - downPosition
        moved = moved || delta.getDistance() > slop
        if (axis == VideoGestureAxis.None) {
            axis = lockGestureAxis(delta.x, delta.y, downPosition.x, width, slop)
        }
        if (axis != VideoGestureAxis.None) {
            gestures.update(axis, delta, width, height)
            change.consume()
        }
        if (!change.pressed) {
            completeVideoGesture(axis, moved, gestures, actions)
            if (axis == VideoGestureAxis.None && !moved) change.consume()
        }
        return change.pressed
    }
}

internal suspend fun AwaitPointerEventScope.trackVideoGesture(
    gestures: VideoGestures,
    progress: () -> Pair<Long, Long>,
    onSeek: (Long) -> Unit,
    onTap: () -> Unit,
    onSpeedBoost: (Boolean) -> Unit = {},
) {
    val down = awaitFirstDown()
    val (position, duration) = progress()
    gestures.begin(position, duration)
    val session =
        VideoGestureSession(
            downPosition = down.position,
            width = size.width.toFloat(),
            height = size.height.toFloat(),
            slop = viewConfiguration.touchSlop,
            gestures = gestures,
            actions = VideoGestureActions(onSeek, onTap, onSpeedBoost),
        )
    var active = true
    try {
        while (active) {
            val event = awaitGestureOrBoostTimeout(down.uptimeMillis, session.canTriggerBoost)
            active = session.processEvent(down.id, event)
        }
    } finally {
        if (session.speedBoosted) onSpeedBoost(false)
        gestures.cancel()
    }
}

private suspend fun AwaitPointerEventScope.awaitGestureOrBoostTimeout(
    downAt: Long,
    canTriggerBoost: Boolean,
): androidx.compose.ui.input.pointer.PointerEvent? {
    val elapsed =
        currentEvent.changes
            .firstOrNull()
            ?.uptimeMillis
            ?.minus(downAt) ?: 0L
    val remaining = LONG_PRESS_BOOST_MS - elapsed
    return if (canTriggerBoost && remaining > 0L) {
        withTimeoutOrNull(remaining) { awaitPointerEvent() }
    } else {
        awaitPointerEvent()
    }
}

private fun completeVideoGesture(
    axis: VideoGestureAxis,
    moved: Boolean,
    gestures: VideoGestures,
    actions: VideoGestureActions,
) {
    if (axis != VideoGestureAxis.None) {
        gestures.finish(actions.onSeek)
    } else if (!moved) {
        actions.onTap()
    }
}

private fun Window.currentBrightness(): Float =
    attributes.screenBrightness.takeIf { it >= 0f }
        ?: (
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, DEFAULT_BRIGHTNESS) /
                SYSTEM_BRIGHTNESS_MAX
        )

private fun Window.setBrightness(value: Float) {
    attributes = attributes.apply { screenBrightness = value }
}
