package com.weiboreopen.app.media

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import com.weiboreopen.app.LocalPipDiagnostics
import com.weiboreopen.app.PipDiagnostics
import com.weiboreopen.core.SingleExoPlayerManager

private const val MILLIS_PER_SECOND = 1000L
private const val SECONDS_PER_MINUTE = 60L
private const val DISABLED_ACTION_ALPHA = 0.45f
internal val MediaControlsBackground = Color(0xDA18181B)

internal fun mediaTime(positionMs: Long): String {
    val totalSeconds = positionMs.coerceAtLeast(0L) / MILLIS_PER_SECOND
    val seconds = (totalSeconds % SECONDS_PER_MINUTE).toString().padStart(2, '0')
    val minutes = totalSeconds / SECONDS_PER_MINUTE
    if (minutes < SECONDS_PER_MINUTE) return "$minutes:$seconds"
    val remainingMinutes = (minutes % SECONDS_PER_MINUTE).toString().padStart(2, '0')
    return "${minutes / SECONDS_PER_MINUTE}:$remainingMinutes:$seconds"
}

@Composable
internal fun MediaVideoSurface(
    manager: SingleExoPlayerManager,
    aspect: Float,
    modifier: Modifier = Modifier,
) {
    val diagnostics = LocalPipDiagnostics.current
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val fitted = fitMediaSize(MediaSize(maxWidth.value, maxHeight.value), aspect)
        key(manager) {
            AndroidView(
                factory = { PlaybackTextureView(it, manager, diagnostics) },
                onRelease = PlaybackTextureView::releaseOutput,
                modifier = Modifier.size(fitted.width.dp, fitted.height.dp),
            )
        }
    }
}

private class PlaybackTextureView(
    context: Context,
    private val manager: SingleExoPlayerManager,
    private val diagnostics: PipDiagnostics?,
) : TextureView(context),
    TextureView.SurfaceTextureListener {
    private var output: Surface? = null

    init {
        surfaceTextureListener = this
    }

    override fun onSurfaceTextureAvailable(
        texture: SurfaceTexture,
        width: Int,
        height: Int,
    ) {
        releaseOutput()
        val surface = Surface(texture)
        output = surface
        manager.attachVideoOutput(surface)
        diagnostics?.event(
            "texture_available",
            "width=$width height=$height output=${System.identityHashCode(surface)}",
        )
    }

    override fun onSurfaceTextureSizeChanged(
        texture: SurfaceTexture,
        width: Int,
        height: Int,
    ) = Unit

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        releaseOutput()
        return true
    }

    fun releaseOutput() {
        val surface = output ?: return
        output = null
        manager.detachVideoOutput(surface)
        surface.release()
        diagnostics?.event("texture_released", "output=${System.identityHashCode(surface)}")
    }
}

@Composable
internal fun MediaAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isSelected: Boolean = false,
    quiet: Boolean = false,
) {
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .background(
                    when {
                        isSelected && quiet -> Color.White.copy(alpha = 0.14f)
                        isSelected -> Color.White
                        quiet -> Color.Transparent
                        else -> MediaControlsBackground
                    },
                ).semantics { selected = isSelected }
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = if (quiet) 7.dp else 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color =
                if (isSelected && !quiet) {
                    Color.Black
                } else {
                    Color.White.copy(
                        alpha = if (enabled) 1f else DISABLED_ACTION_ALPHA,
                    )
                },
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
    }
}

@Composable
internal fun PauseMediaOnStop(onStop: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestOnStop = rememberUpdatedState(onStop)
    DisposableEffect(lifecycle) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) latestOnStop.value()
            }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

/** Associates overlay cleanup with the item that overlay actually started. */
internal class OverlayPlayback(
    val manager: SingleExoPlayerManager,
) {
    val player: Player = manager.player
    private var sessionId: Long? = null
    private var originalRepeatMode = Player.REPEAT_MODE_OFF
    private var originalSpeed = 1f
    private var originalVolume = 1f

    val ownsPlayback: Boolean
        get() = sessionId == manager.playbackSessionId

    fun play(
        url: String,
        positionMs: Long = 0L,
        autoPlay: Boolean = true,
        loop: Boolean = false,
        start: (() -> Unit)? = null,
        refreshUrl: (suspend () -> String?)? = null,
    ) {
        if (!ownsPlayback) {
            originalRepeatMode = player.repeatMode
            originalSpeed = player.playbackParameters.speed
            originalVolume = player.volume
        }
        val previousSession = manager.playbackSessionId
        if (start == null) {
            manager.play(listOf(url), 0, refreshUrl?.let { refresh -> { listOfNotNull(refresh()) } })
        } else {
            start()
        }
        if (manager.playbackSessionId == previousSession) return
        sessionId = manager.playbackSessionId
        player.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        if (positionMs > 0) player.seekTo(positionMs)
        player.playWhenReady = autoPlay
    }

    fun pause() {
        if (ownsPlayback) manager.pause()
    }

    fun close() {
        if (ownsPlayback) {
            manager.stop()
            player.repeatMode = originalRepeatMode
            player.setPlaybackSpeed(originalSpeed)
            player.volume = originalVolume
        }
        sessionId = null
    }
}
