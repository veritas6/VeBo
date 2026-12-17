package com.weiboreopen.app

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.view.allViews
import androidx.lifecycle.viewModelScope
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.ReaderStyle
import com.weiboreopen.app.design.WeiboDesignTheme
import com.weiboreopen.app.design.findActivity
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.media.MultiVideoPlayerOverlay
import com.weiboreopen.app.media.VideoPlayerActions
import com.weiboreopen.core.Playback
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

private const val BACK_SCALE_DROP = 0.08f
private const val VIDEO_TICKET = "video_ticket"
private const val PIP_FIRST_SAMPLE_DELAY_MS = 500L
private const val PIP_SECOND_SAMPLE_GAP_MS = 600L

/** A process-only ticket, never a serialized post or a second ViewModel/player. Main thread only. */
internal class VideoSession(
    val model: WeiboAppViewModel,
    val source: AppSource,
    val route: MediaPage.Videos,
    val snackbar: SnackbarHostState,
    val onOfficialLogin: () -> Unit,
) {
    val ticket = UUID.randomUUID().toString()
    var close: (() -> Unit)? = null
    var diagnostics: PipDiagnostics? = null

    fun notice(message: String) {
        snackbar.currentSnackbarData?.dismiss()
        source.scope.launch { snackbar.showSnackbar(message) }
    }
}

internal object VideoSessions {
    private var current by mutableStateOf<VideoSession?>(null)

    fun replace(session: VideoSession) {
        current?.let { close(it, VideoCloseReason.Replace) }
        current = session
    }

    fun claim(ticket: String?): VideoSession? =
        current?.takeIf { it.ticket == ticket && it.close == null && it.model.source.value === it.source }

    fun owns(model: WeiboAppViewModel): Boolean = current?.model === model

    fun owns(session: VideoSession): Boolean = current === session && session.model.source.value === session.source

    fun closeFor(model: WeiboAppViewModel) {
        current?.takeIf { it.model === model }?.let { close(it, VideoCloseReason.SourceOrWorkspace) }
    }

    fun closeTicket(ticket: String?) {
        current?.takeIf { it.ticket == ticket }?.let { close(it, VideoCloseReason.SystemAction) }
    }

    fun close(
        session: VideoSession,
        reason: VideoCloseReason = VideoCloseReason.ExplicitOrEnded,
    ) {
        if (current !== session) return
        session.diagnostics?.event("close", "reason=$reason")
        session.diagnostics?.sample("close_before")
        current = null
        session.close?.invoke()
        session.close = null
    }
}

/** Invoked by the system's PiP × action, not by visibility/lifecycle callbacks. */
class VideoCloseReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        VideoSessions.closeTicket(intent.getStringExtra(VIDEO_TICKET))
    }
}

// Keep the opaque PiP window and native slide-out. Only preview the gesture while the surface is mounted.
@Composable
internal fun VideoPredictiveBack(
    progress: Animatable<Float, AnimationVector1D>,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val reduced = rememberReducedMotion()
    PredictiveBackHandler { events ->
        val start = progress.value
        try {
            events.collect { event ->
                if (!reduced) progress.snapTo(start + (1f - start) * event.progress.coerceIn(0f, 1f))
            }
            onClose()
        } catch (cancelled: CancellationException) {
            scope.launch { progress.animateTo(0f, Motion.springOrSnap(Motion.Expressive, reduced)) }
            throw cancelled
        }
    }
}

class VideoActivity : ComponentActivity() {
    private val playbackLifecycle = PipPlaybackLifecycle()
    private var saveSound: VideoSaveSound? = null
    private var session: VideoSession? = null
    private var activePipRatio: Rational? = null
    private var dismissing by mutableStateOf(false)
    private val activeSession get() = session?.takeIf(VideoSessions::owns)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = VideoSessions.claim(intent.getStringExtra(VIDEO_TICKET))
        if (binding == null) {
            finish()
            return
        }
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        configureVideoTransitions()
        session = binding
        saveSound = videoSaveSound(this, binding)
        binding.diagnostics?.start(this)
        binding.close = { dismiss(binding) }
        enableEdgeToEdge()
        setContent {
            val source by binding.model.source.collectAsState()
            if (source === binding.source && (VideoSessions.owns(binding) || dismissing)) {
                VideoContent(binding)
            } else {
                LaunchedEffect(Unit) { VideoSessions.close(binding, VideoCloseReason.SourceOrWorkspace) }
            }
        }
    }

    private fun configureVideoTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.video_slide_in, R.anim.video_underlay_exit)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.video_underlay_enter, R.anim.video_slide_out)
        }
    }

    override fun onStart() {
        super.onStart()
        activeSession?.let { playbackLifecycle.started(it.model.player) }
        session?.diagnostics?.sample("activity_start")
    }

    override fun onResume() {
        super.onResume()
        playbackLifecycle.resumed()
        activeSession?.model?.reportPipPlayback("resume")
        session?.diagnostics?.sample("activity_resume")
    }

    override fun onPause() {
        playbackLifecycle.paused()
        activeSession?.model?.reportPipPlayback("pause")
        session?.diagnostics?.sample("activity_pause")
        super.onPause()
    }

    override fun onStop() {
        session?.diagnostics?.sample("activity_stop_before")
        activeSession?.let {
            val sampled = it.model.reportPipPlayback("stop_before")
            if (playbackLifecycle.stopped(isChangingConfigurations, it.model.player)) {
                VideoSessions.close(it, VideoCloseReason.StopAfterExit)
            } else if (sampled) {
                it.model.reportPipPlayback("background_paused", includeIdle = true)
            }
        }
        session?.diagnostics?.sample("activity_stop_after")
        super.onStop()
    }

    override fun onDestroy() {
        saveSound?.close()
        saveSound = null
        session?.diagnostics?.sample("activity_destroy_before")
        session?.let { VideoSessions.close(it, VideoCloseReason.Destroy) }
        super.onDestroy()
        session?.diagnostics?.finish()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        session?.diagnostics?.sample("user_leave_hint")
        val ratio = activePipRatio ?: return
        val manager = activeSession?.model?.initializedPlayer ?: return
        if (!playbackLifecycle.inPipMode && manager.player.isPlaying) tryEnterPip(ratio)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        val dismissed = playbackLifecycle.modeChanged(isInPictureInPictureMode)
        session?.diagnostics?.event("mode", "pip=$isInPictureInPictureMode dismiss=$dismissed")
        session?.diagnostics?.sample("mode_changed")
        activeSession?.let {
            it.model.reportPipPlayback(if (isInPictureInPictureMode) "enter" else "exit")
            if (dismissed) VideoSessions.close(it, VideoCloseReason.ExitAfterStop)
        }
    }

    private fun tryEnterPip(ratio: Rational): Boolean {
        val binding =
            activeSession.takeIf {
                packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
            } ?: return false
        binding.diagnostics?.sample("enter_request")
        val closeIntent = Intent(this, VideoCloseReceiver::class.java).putExtra(VIDEO_TICKET, binding.ticket)
        // Each immutable PendingIntent has its own identity; a late × can never close the next clip.
        closeIntent.identifier = binding.ticket
        val pending = PendingIntent.getBroadcast(this, 0, closeIntent, PendingIntent.FLAG_IMMUTABLE)
        val action =
            RemoteAction(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "关闭",
                "关闭视频",
                pending,
            )
        return runCatching {
            enterPictureInPictureMode(
                PictureInPictureParams
                    .Builder()
                    .setAspectRatio(ratio)
                    .setSeamlessResizeEnabled(true)
                    .apply {
                        val views = window.decorView.allViews.filterIsInstance<TextureView>()
                        val surface = views.firstOrNull { it.isAvailable }
                        val bounds = Rect()
                        if (surface?.getGlobalVisibleRect(bounds) == true) setSourceRectHint(bounds)
                    }.setCloseAction(action)
                    .build(),
            )
        }.getOrDefault(false).also { binding.diagnostics?.event("enter_result", "entered=$it") }
    }

    private fun dismiss(binding: VideoSession) {
        val model = binding.model
        val manager = model.player
        val sampled = model.reportPipPlayback("stop_before")
        playbackLifecycle.dismiss()
        binding.diagnostics?.sample("dismiss_after")
        activePipRatio = null
        if (sampled) {
            val playbackId = manager.playbackSessionId
            model.reportPipPlayback("dismissed", includeIdle = true)
            model.viewModelScope.launch {
                delay(PIP_FIRST_SAMPLE_DELAY_MS)
                if (manager.playbackSessionId == playbackId && !manager.hasActiveMedia) {
                    model.reportPipPlayback("dismiss_sample_1", includeIdle = true)
                }
                delay(PIP_SECOND_SAMPLE_GAP_MS)
                if (manager.playbackSessionId == playbackId && !manager.hasActiveMedia) {
                    model.reportPipPlayback("dismiss_sample_2", includeIdle = true)
                }
            }
        }
        dismissing = true
        if (!isFinishing) {
            finish()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                @Suppress("DEPRECATION")
                overridePendingTransition(R.anim.video_underlay_enter, R.anim.video_slide_out)
            }
        }
    }

    @Composable
    private fun VideoContent(binding: VideoSession) {
        val state by binding.model.state.collectAsState()
        val prefs by binding.model.readerPreferences.collectAsState()
        val dark =
            when (state.appearance) {
                Appearance.System -> isSystemInDarkTheme()
                Appearance.Light -> false
                Appearance.Dark -> true
            }
        val style =
            remember(prefs) {
                ReaderStyle(
                    prefs.fontScale,
                    prefs.lineSpacing,
                    prefs.longPressToLike,
                    prefs.mediaReading,
                    prefs.feedReading,
                )
            }
        WeiboDesignTheme(dark, state.palette) {
            CompositionLocalProvider(
                LocalReaderStyle provides style,
                LocalPipPlaybackLifecycle provides playbackLifecycle,
                LocalPipDiagnostics provides binding.diagnostics,
            ) {
                VideoScreen(binding)
            }
        }
    }

    private suspend fun refreshVideo(
        binding: VideoSession,
        clip: Int,
    ) = binding.source
        .request {
            (binding.source.repository.detail(binding.route.post.mblogId) as? WeiboResult.Success)
                ?.value
                ?.videos
                ?.filter { it.preferredUrl != null }
                ?.getOrNull(clip)
        }.takeIf { VideoSessions.owns(binding) }

    @Composable
    private fun VideoScreen(binding: VideoSession) {
        val source = binding.source
        val repository = source.repository
        val route = binding.route
        var cast by remember { mutableStateOf<Playback?>(null) }
        val progress = remember(playbackLifecycle.inPipMode) { Animatable(0f) }
        Box(Modifier.fillMaxSize()) {
            if (!playbackLifecycle.inPipMode) VideoPredictiveBack(progress) { VideoSessions.close(binding) }
            MultiVideoPlayerOverlay(
                videos = route.post.videos,
                initialIndex = route.index,
                playerManager = binding.model.player,
                actions =
                    VideoPlayerActions(
                        onClose = { VideoSessions.close(binding) },
                        resumeScope = "${source.accountScope}:${route.post.id}",
                        onSaveVideo = {
                            saveMedia(
                                source,
                                repository.saveVideo(PostMedia.Video(null, listOf(it)), preventDuplicate = true),
                                binding::notice,
                                onCompleted = { outcome -> saveSound?.completed(outcome) },
                            )
                        },
                        onCastVideo = { cast = it },
                        onRefreshExpiredUrl = { clip -> refreshVideo(binding, clip) },
                        onPlayClip = { clip, variant ->
                            if (VideoSessions.owns(binding)) {
                                repository.playVideos(binding.model.player, route.post, clip, variant)
                            }
                        },
                        onOfficialLogin = {
                            if (VideoSessions.owns(binding)) {
                                VideoSessions.close(binding)
                                binding.onOfficialLogin()
                            }
                        },
                    ),
                onRequestPip = ::tryEnterPip,
                inPictureInPictureMode = playbackLifecycle.inPipMode,
                onAutoPipAspectRatioChanged = { activePipRatio = it },
                useComposeTransition = false,
                modifier =
                    Modifier.graphicsLayer {
                        scaleX = 1f - BACK_SCALE_DROP * progress.value
                        scaleY = scaleX
                    },
            )
            if (!playbackLifecycle.inPipMode) {
                SnackbarHost(binding.snackbar, Modifier.align(Alignment.BottomCenter))
                cast?.let {
                    CastPane(it, source, { if (VideoSessions.owns(binding)) binding.model.pause() }, binding::notice) {
                        cast = null
                    }
                }
            }
        }
    }

    internal companion object {
        fun open(
            context: Context,
            model: WeiboAppViewModel,
            source: AppSource,
            route: MediaPage.Videos,
            snackbar: SnackbarHostState,
            onOfficialLogin: () -> Unit,
        ) {
            if (model.source.value !== source) return
            val binding = VideoSession(model, source, route, snackbar, onOfficialLogin)
            if (context.findActivity()?.intent?.pipDiagnosticsEnabled(source.accountScope) == true) {
                binding.diagnostics = PipDiagnostics(model.player)
            }
            VideoSessions.replace(binding)
            context.startActivity(Intent(context, VideoActivity::class.java).putExtra(VIDEO_TICKET, binding.ticket))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                @Suppress("DEPRECATION")
                context.findActivity()?.overridePendingTransition(R.anim.video_slide_in, R.anim.video_underlay_exit)
            }
        }
    }
}
