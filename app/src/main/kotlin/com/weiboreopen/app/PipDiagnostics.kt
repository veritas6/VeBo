package com.weiboreopen.app

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.weiboreopen.app.design.findActivity
import com.weiboreopen.core.SingleExoPlayerManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal val LocalPipDiagnostics = staticCompositionLocalOf<PipDiagnostics?> { null }

internal const val PIP_DIAG_TAG = "WeiboPipDiag"
private const val SAMPLE_MS = 1_000L
private const val SURFACE_SAMPLE_MS = 200L

internal fun Intent.pipDiagnosticsEnabled(accountScope: String): Boolean =
    BuildConfig.DEBUG &&
        (
            accountScope == "loopback-isolated" ||
                accountScope == persistentFixtureScope(true, getStringExtra("fixture_storage_id"))
        ) &&
        getBooleanExtra("loopback", false) &&
        getBooleanExtra("isolated_loopback", false) &&
        getBooleanExtra("pip_diagnostics", false)

@Composable
internal fun ObservePipMainRoute(
    context: Context,
    source: AppSource,
    tab: HomeTab,
    page: AppPage?,
) {
    if (context.findActivity()?.intent?.pipDiagnosticsEnabled(source.accountScope) != true) return
    val route = page?.javaClass?.simpleName ?: tab.name
    LaunchedEffect(route) {
        PipDiagnostics.observeRoute(route)
    }
}

internal enum class VideoCloseReason {
    Replace,
    SourceOrWorkspace,
    SystemAction,
    StopAfterExit,
    ExitAfterStop,
    Destroy,
    ExplicitOrEnded,
}

/** Temporary observation only. All calls and snapshots use the application thread and device elapsed time. */
@OptIn(UnstableApi::class)
internal class PipDiagnostics(
    private val manager: SingleExoPlayerManager,
) {
    private val trial = ++nextTrial
    private val player get() = manager.player as ExoPlayer
    private var activity: ComponentActivity? = null
    private var boundView: SurfaceView? = null
    private var lastWindow = ""
    private val surfaceProbe = PipSurfaceProbe(::event)

    fun event(
        phase: String,
        detail: String = "",
    ) {
        Log.d(PIP_DIAG_TAG, "ms=${SystemClock.elapsedRealtime()} trial=$trial phase=$phase $detail")
    }

    fun start(owner: ComponentActivity) {
        activity = owner
        event("activity_attach", "activity=${identity(owner)} route=$mainRoute")
        player.addAnalyticsListener(analytics)
        owner.lifecycleScope.launch {
            while (isActive) {
                sample("tick")
                delay(SAMPLE_MS)
            }
        }
        owner.lifecycleScope.launch {
            while (isActive) {
                sampleSurfaceCopy()
                delay(SURFACE_SAMPLE_MS)
            }
        }
    }

    fun sample(phase: String) {
        val decoder = player.videoDecoderCounters
        decoder?.ensureUpdated()
        event(
            phase,
            "session=${manager.playbackSessionId} generation=${player.currentMediaItem?.mediaId?.toLongOrNull()} " +
                "active=${manager.hasActiveMedia} position_ms=${player.currentPosition} " +
                "duration_ms=${player.duration} " +
                "speed=${player.playbackParameters.speed} volume=${player.volume} " +
                "state=${player.playbackState} ready=${player.playWhenReady} playing=${player.isPlaying} " +
                "counter=${identity(decoder)} rendered=${decoder?.renderedOutputBufferCount} " +
                "dropped=${decoder?.droppedBufferCount}",
        )
        observeWindow()
        boundView?.let { event("surface_tick", surfaceFields(it)) }
    }

    private fun sampleSurfaceCopy() {
        val view = boundView ?: return
        val media = player.currentMediaItem?.takeIf { isPipMotionFixture(it.localConfiguration?.uri) } ?: return
        val surface = view.holder.surface
        val session = manager.playbackSessionId
        val generation = media.mediaId.toLongOrNull()
        val fields =
            "session=$session generation=$generation view=${identity(view)} position_ms=${player.currentPosition}"
        surfaceProbe.request(surface, fields) {
            boundView === view &&
                view.holder.surface === surface &&
                manager.playbackSessionId == session &&
                player.currentMediaItem == media
        }
    }

    private fun observeWindow() {
        val owner = activity ?: return
        val decor = owner.window.decorView
        val fields =
            "activity=${identity(owner)} attached=${decor.isAttachedToWindow} focused=${decor.hasWindowFocus()} " +
                "visible=${decor.visibility} window_visibility=${decor.windowVisibility} shown=${decor.isShown} " +
                "width=${decor.width} height=${decor.height} pip=${owner.isInPictureInPictureMode} " +
                "finishing=${owner.isFinishing} changing=${owner.isChangingConfigurations}"
        if (fields != lastWindow) {
            lastWindow = fields
            event("window", fields)
        }
    }

    fun bind(view: SurfaceView) {
        event("bind_before", surfaceFields(view))
        view.holder.addCallback(SurfaceObservation(view, this))
        view.addOnAttachStateChangeListener(SurfaceAttachment(this))
    }

    fun bound(view: SurfaceView) {
        boundView = view
        event("bind_after", surfaceFields(view))
    }

    fun clear(view: SurfaceView) {
        event("clear_before", surfaceFields(view))
    }

    fun cleared(view: SurfaceView) {
        event("clear_after", surfaceFields(view))
        if (boundView === view) boundView = null
    }

    fun finish() {
        sample("activity_destroyed")
        player.removeAnalyticsListener(analytics)
        activity = null
        surfaceProbe.close()
        boundView = null
    }

    private val analytics =
        object : AnalyticsListener {
            override fun onRenderedFirstFrame(
                eventTime: AnalyticsListener.EventTime,
                output: Any,
                renderTimeMs: Long,
            ) {
                event(
                    "first_frame",
                    "generation=${eventGeneration(eventTime)} output=${identity(output)} render_ms=$renderTimeMs",
                )
            }

            override fun onPlaybackStateChanged(
                eventTime: AnalyticsListener.EventTime,
                state: Int,
            ) {
                sample("playback_state_$state")
            }

            override fun onPlaybackParametersChanged(
                eventTime: AnalyticsListener.EventTime,
                playbackParameters: PlaybackParameters,
            ) {
                sample("playback_parameters")
            }

            override fun onPositionDiscontinuity(
                eventTime: AnalyticsListener.EventTime,
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                event(
                    "position_discontinuity",
                    "session=${manager.playbackSessionId} old_ms=${oldPosition.positionMs} " +
                        "new_ms=${newPosition.positionMs} reason=$reason event_ms=${eventTime.realtimeMs}",
                )
                sample("discontinuity_sample")
            }

            override fun onPlayerError(
                eventTime: AnalyticsListener.EventTime,
                error: PlaybackException,
            ) {
                event("player_error", "generation=${eventGeneration(eventTime)} code=${error.errorCode}")
            }
        }

    private fun eventGeneration(eventTime: AnalyticsListener.EventTime): Long? =
        if (eventTime.windowIndex !in 0 until eventTime.timeline.windowCount) {
            null
        } else {
            eventTime.timeline
                .getWindow(eventTime.windowIndex, Timeline.Window())
                .mediaItem.mediaId
                .toLongOrNull()
        }

    private class SurfaceObservation(
        private val view: SurfaceView,
        private val diagnostics: PipDiagnostics,
    ) : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = diagnostics.event("surface_create", surfaceFields(view))

        override fun surfaceChanged(
            holder: SurfaceHolder,
            format: Int,
            width: Int,
            height: Int,
        ) {
            diagnostics.event("surface_change", "${surfaceFields(view)} buffer_width=$width buffer_height=$height")
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) = diagnostics.event("surface_destroy", surfaceFields(view))
    }

    private class SurfaceAttachment(
        private val diagnostics: PipDiagnostics,
    ) : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) =
            diagnostics.event("surface_attach", surfaceFields(view as SurfaceView))

        override fun onViewDetachedFromWindow(view: View) =
            diagnostics.event("surface_detach", surfaceFields(view as SurfaceView))
    }

    companion object {
        private var nextTrial = 0L
        private var mainRoute = "unknown"

        fun observeRoute(route: String) {
            mainRoute = route
            Log.d(PIP_DIAG_TAG, "ms=${SystemClock.elapsedRealtime()} trial=$nextTrial phase=main_route route=$route")
        }

        private fun identity(value: Any?): Int = System.identityHashCode(value)

        private fun surfaceFields(view: SurfaceView): String =
            "view=${identity(view)} surface=${identity(view.holder.surface)} valid=${view.holder.surface.isValid} " +
                "attached=${view.isAttachedToWindow} shown=${view.isShown} visibility=${view.visibility} " +
                "window_visibility=${view.windowVisibility} width=${view.width} height=${view.height}"
    }
}
