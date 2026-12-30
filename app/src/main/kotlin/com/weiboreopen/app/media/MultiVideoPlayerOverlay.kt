package com.weiboreopen.app.media

import android.content.pm.PackageManager
import android.content.res.Configuration
import android.util.Rational
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import coil3.compose.AsyncImage
import com.weiboreopen.app.LocalPipDiagnostics
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.SyncDialogSystemBars
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.findActivity
import com.weiboreopen.app.design.rememberScreenTransition
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.NetworkQualityAdvisor
import com.weiboreopen.core.Playback
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.SingleExoPlayerManager
import com.weiboreopen.core.isMediaPlaybackDenied
import com.weiboreopen.core.isMediaVerificationRequired
import com.weiboreopen.core.rendition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

private const val DEFAULT_VIDEO_ASPECT = 16f / 9f
private const val QUALITY_TIMEOUT_MS = 12_000L
private const val PROGRESS_INTERVAL_MS = 200L
private const val CONTROLS_HIDE_DELAY_MS = 3500L
private const val VIDEO_UNAVAILABLE_MESSAGE = "当前视频暂不可播"
private const val VIDEO_VERIFICATION_MESSAGE = "视频需要官方验证"
private val VideoErrorBackground = Color(0xF018181B)
private val playbackSpeeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

/** [initialIndex] is relative to the video-only list. */
@Suppress("LongParameterList") // Public options are individually defaulted for source compatibility.
@Composable
fun MultiVideoPlayerOverlay(
    videos: List<PostMedia.Video>,
    initialIndex: Int,
    playerManager: SingleExoPlayerManager,
    actions: VideoPlayerActions,
    modifier: Modifier = Modifier,
    defaultFullscreen: Boolean = LocalReaderStyle.current.mediaReading.videoFullscreen,
    autoCloseOnEnd: Boolean = LocalReaderStyle.current.mediaReading.closeVideoOnEnd,
    defaultMuted: Boolean = false,
    gesturesEnabled: Boolean = LocalReaderStyle.current.mediaReading.videoGestures,
    onRequestPip: ((Rational) -> Boolean)? = null,
    inPictureInPictureMode: Boolean = false,
    onAutoPipAspectRatioChanged: ((Rational?) -> Unit)? = null,
    useComposeTransition: Boolean = true,
) {
    if (videos.isEmpty()) return
    val state = rememberVideoOverlayState(videos, initialIndex, playerManager, actions, defaultMuted)
    val diagnostics = LocalPipDiagnostics.current
    val closeNow = {
        diagnostics?.sample("overlay_explicit_close")
        state.close()
        actions.onClose()
    }
    var isFullscreen by rememberSaveable { mutableStateOf(defaultFullscreen) }
    val fullscreen = isFullscreen && !inPictureInPictureMode && state.canRotate
    ResetVideoPresentation(state, inPictureInPictureMode) { isFullscreen = false }
    val transition =
        if (useComposeTransition) {
            rememberScreenTransition(backEnabled = !inPictureInPictureMode && !fullscreen, onClose = closeNow)
        } else {
            null
        }
    BackHandler(enabled = fullscreen) { isFullscreen = false }
    val closeAction: () -> Unit = {
        when {
            fullscreen -> isFullscreen = false
            transition != null -> transition.close()
            else -> closeNow()
        }
    }
    VideoOrientation(fullscreenVideoOrientation(fullscreen, state.orientationAspect))
    SyncDialogSystemBars(darkBackground = true, immersiveFullscreen = fullscreen)
    ObserveVideoPlayback(state, playerManager, actions, autoCloseOnEnd, inPictureInPictureMode)
    ObserveAutoPipRatio(state, inPictureInPictureMode, onAutoPipAspectRatioChanged)
    val requestPip = rememberPipAction(state, onRequestPip)
    val containerModifier =
        if (inPictureInPictureMode || transition == null) {
            modifier.fillMaxSize().background(Color.Black)
        } else {
            transition.transform(modifier.fillMaxSize()).background(Color.Black)
        }
    Box(containerModifier) {
        // Preserve the rendering surface across PiP entry, wake and expansion.
        VideoOverlayContent(state, Modifier.fillMaxSize().videoPanelInset(state.panel, inPictureInPictureMode))
        if (!inPictureInPictureMode) {
            VideoInteractiveContent(
                state,
                actions,
                VideoControlActions(fullscreen, { isFullscreen = !isFullscreen }, requestPip, closeAction),
                gesturesEnabled,
            )
        }
    }
}

@Composable
private fun ResetVideoPresentation(
    state: VideoOverlayState,
    pip: Boolean,
    exitFullscreen: () -> Unit,
) {
    LaunchedEffect(state.orientationAspect, pip, state.error) {
        if (state.orientationAspect != null && !state.canRotate) exitFullscreen()
        if (pip || state.error != null) state.panel = null
    }
}

@Composable
private fun rememberVideoOverlayState(
    videos: List<PostMedia.Video>,
    initialIndex: Int,
    playerManager: SingleExoPlayerManager,
    actions: VideoPlayerActions,
    defaultMuted: Boolean,
): VideoOverlayState {
    val context = LocalContext.current
    val quality by rememberUpdatedState(LocalReaderStyle.current.mediaReading.videoQuality)
    val refresh by rememberUpdatedState(actions.onRefreshExpiredUrl)
    return remember(playerManager, videos, initialIndex, actions.resumeScope) {
        VideoOverlayState(
            videos,
            initialIndex.coerceIn(videos.indices),
            OverlayPlayback(playerManager),
            actions.onPlayClip,
            defaultMuted,
            resume = actions.resumeScope?.let { VideoResume(context, it, videos.map { clip -> clip.objectId }) },
            refreshClip = { refresh(it) },
            selectVariant = { variants ->
                variants.getOrNull(
                    NetworkQualityAdvisor.choosePreferredVideoIndex(
                        variants,
                        NetworkQualityAdvisor.isUnmeteredWifi(context),
                        quality,
                    ),
                )
            },
        )
    }
}

@Composable
private fun ObserveVideoPlayback(
    state: VideoOverlayState,
    playerManager: SingleExoPlayerManager,
    actions: VideoPlayerActions,
    autoCloseOnEnd: Boolean,
    inPictureInPictureMode: Boolean,
) {
    val pipLifecycle = com.weiboreopen.app.LocalPipPlaybackLifecycle.current
    val diagnostics = LocalPipDiagnostics.current
    if (pipLifecycle == null) {
        PauseMediaOnStop(state::pause)
    }
    DisposableEffect(state, pipLifecycle) {
        val dismiss: () -> Unit = state::close
        pipLifecycle?.onDismiss = dismiss
        onDispose {
            if (pipLifecycle?.onDismiss === dismiss) pipLifecycle.onDismiss = null
        }
    }
    DisposableEffect(state) {
        diagnostics?.sample("overlay_effect_start")
        state.player.addListener(state.listener)
        state.select(state.index)
        onDispose {
            diagnostics?.sample("overlay_dispose")
            state.player.removeListener(state.listener)
            state.close()
        }
    }
    LaunchedEffect(state, playerManager) {
        playerManager.evidence.collect { state.readProgress(failed = it.failed) }
    }
    LaunchedEffect(state, state.index, state.refreshing) {
        if (state.refreshing) state.refresh()
    }
    LaunchedEffect(state, state.variant) {
        delay(QUALITY_TIMEOUT_MS)
        state.readProgress(checkSwitch = true)
    }
    LaunchedEffect(state, state.isPlaying) {
        while (state.isPlaying) {
            state.readProgress()
            delay(PROGRESS_INTERVAL_MS)
        }
    }
    LaunchedEffect(state, state.ended, state.index, autoCloseOnEnd, inPictureInPictureMode) {
        if (shouldCloseEndedVideo(autoCloseOnEnd, state.ended, inPictureInPictureMode)) {
            diagnostics?.sample("overlay_auto_end")
            state.close()
            actions.onClose()
        }
    }
}

@Composable
private fun VideoOrientation(orientation: Int?) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity, orientation) {
        val previous = activity?.requestedOrientation
        if (activity != null && orientation != null) activity.requestedOrientation = orientation
        onDispose {
            if (activity != null && orientation != null && previous != null) activity.requestedOrientation = previous
        }
    }
}

private const val PIP_ASPECT_SCALE = 1000

@Composable
private fun ObserveAutoPipRatio(
    state: VideoOverlayState,
    inPictureInPictureMode: Boolean,
    onAutoPipAspectRatioChanged: ((Rational?) -> Unit)?,
) {
    if (onAutoPipAspectRatioChanged == null) return
    val latestCallback by rememberUpdatedState(onAutoPipAspectRatioChanged)
    val ratio =
        if (state.isPlaying && !inPictureInPictureMode) {
            val aspect = state.aspect
            val variant = state.variant
            val videoSize = state.player.videoSize
            val (width, height) =
                safePipAspectRatio(
                    videoSize.width.takeIf { it > 0 } ?: variant?.width ?: (aspect * PIP_ASPECT_SCALE).toInt(),
                    videoSize.height.takeIf { it > 0 } ?: variant?.height ?: PIP_ASPECT_SCALE,
                )
            Rational(width, height)
        } else {
            null
        }
    LaunchedEffect(ratio) { latestCallback(ratio) }
    DisposableEffect(Unit) { onDispose { latestCallback(null) } }
}

@Composable
private fun rememberPipAction(
    state: VideoOverlayState,
    onRequestPip: ((Rational) -> Boolean)?,
): (() -> Unit)? {
    val activity = LocalContext.current.findActivity()
    val supported = activity?.packageManager?.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) == true
    if (!supported || onRequestPip == null) return null
    return {
        val videoSize = state.player.videoSize
        val (width, height) =
            safePipAspectRatio(
                videoSize.width.takeIf { it > 0 } ?: state.variant?.width ?: 0,
                videoSize.height.takeIf { it > 0 } ?: state.variant?.height ?: 0,
            )
        val ratio = Rational(width, height)
        onRequestPip(ratio)
    }
}

private data class VideoControlActions(
    val fullscreen: Boolean,
    val toggleFullscreen: () -> Unit,
    val requestPip: (() -> Unit)?,
    val close: () -> Unit,
)

@Composable
private fun VideoInteractiveContent(
    state: VideoOverlayState,
    actions: VideoPlayerActions,
    controls: VideoControlActions,
    gesturesEnabled: Boolean,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var interacting by remember { mutableStateOf(false) }
    val gestures = rememberVideoGestures()
    val toggle = { controlsVisible = !controlsVisible }
    LaunchedEffect(
        controlsVisible,
        state.speedBoostActive,
        state.isPlaying,
        gestures.hud,
        interacting,
        state.panel,
        state.index,
        controls.fullscreen,
    ) {
        val canHide = controlsVisible && state.isPlaying && !state.speedBoostActive
        val idle = !interacting && state.panel == null
        if (canHide && gestures.hud == null && idle) {
            delay(CONTROLS_HIDE_DELAY_MS)
            controlsVisible = false
        }
    }
    Box(Modifier.fillMaxSize()) {
        VideoGestureLayer(state, gestures, gesturesEnabled, controlsVisible, toggle)
        val visible = controlsVisible || state.speedBoostActive || state.error != null || state.ended
        MediaChrome(state.panel == null && visible) {
            VideoOverlayControls(
                state,
                actions,
                controls,
                Modifier.fillMaxSize().safeDrawingPadding(),
                onInteraction = { interacting = it },
            )
        }
        VideoPanels(state, actions)
        gestures.hud?.let { VideoGestureHud(it, Modifier.align(Alignment.Center)) }
    }
}

@Composable
private fun VideoGestureLayer(
    state: VideoOverlayState,
    gestures: VideoGestures,
    enabled: Boolean,
    controlsVisible: Boolean,
    onTap: () -> Unit,
) {
    val label = if (controlsVisible) "隐藏控制" else "显示控制"
    val latestTap by rememberUpdatedState(onTap)
    val modifier =
        if (enabled) {
            Modifier
                .semantics {
                    onClick(label) {
                        latestTap()
                        true
                    }
                }.pointerInput(state, state.index, gestures) {
                    coroutineScope {
                        var single: Job? = null
                        awaitEachGesture {
                            trackVideoGesture(
                                gestures = gestures,
                                progress = { state.positionMs to state.durationMs },
                                onSeek = state::seek,
                                onTap = {
                                    if (single?.isActive == true) {
                                        single?.cancel()
                                        single = null
                                        state.togglePlayback()
                                    } else {
                                        single =
                                            launch {
                                                delay(viewConfiguration.doubleTapTimeoutMillis)
                                                latestTap()
                                            }
                                    }
                                },
                                onSpeedBoost = { state.speedBoostActive = it },
                            )
                        }
                    }
                }
        } else {
            Modifier.combinedClickable(onClickLabel = label, onDoubleClick = state::togglePlayback, onClick = onTap)
        }
    Box(modifier.fillMaxSize())
}

@Composable
private fun VideoOverlayContent(
    state: VideoOverlayState,
    modifier: Modifier = Modifier,
) {
    val diagnostics = LocalPipDiagnostics.current
    val hasVariant = state.variant != null
    val hasError = state.error != null
    val evidence by state.manager.evidence.collectAsState()
    val cover = !evidence.videoOutputReady
    LaunchedEffect(diagnostics, hasVariant, hasError, cover) {
        diagnostics?.event("overlay", "variant=$hasVariant error=$hasError cover=$cover")
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (state.variant != null && state.error == null) {
            MediaVideoSurface(state.manager, state.aspect, Modifier.fillMaxSize())
        }
        AsyncImage(
            model = state.clip.cover,
            contentDescription = null,
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (cover) 1f else 0f },
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
private fun VideoOverlayControls(
    state: VideoOverlayState,
    actions: VideoPlayerActions,
    controls: VideoControlActions,
    modifier: Modifier = Modifier,
    onInteraction: (Boolean) -> Unit,
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Box(modifier.padding(horizontal = 4.dp, vertical = 6.dp)) {
        val shade = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent))
        VideoHeader(state, controls, Modifier.align(Alignment.TopCenter).background(shade).padding(bottom = 12.dp))
        if (state.error != null) {
            VideoError(state, actions.onOfficialLogin, Modifier.align(Alignment.Center))
        } else {
            if (state.ended) {
                val hasNext = state.index + 1 < state.clipCount
                MediaAction(
                    if (hasNext) "播放下一段" else "重新播放",
                    { if (hasNext) state.select(state.index + 1) else state.togglePlayback() },
                    Modifier.align(Alignment.Center),
                )
            }
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)))),
            ) {
                VideoProgress(state, compact = !landscape, onInteraction = onInteraction)
                VideoTransport(state, controls)
            }
        }
    }
}

@Composable
private fun VideoHeader(
    state: VideoOverlayState,
    controls: VideoControlActions,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        PlayerButton(SocialGlyph.Back, controls.close)
        if (state.clipCount > 1) {
            Row(
                Modifier
                    .height(48.dp)
                    .clip(CircleShape)
                    .semantics { contentDescription = "选段" }
                    .clickable { state.panel = VideoPanel.Clips }
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SocialIcon(SocialGlyph.Menu, Color.White, Modifier.size(20.dp))
                Text("${state.index + 1} / ${state.clipCount}", color = Color.White)
            }
        }
        Spacer(Modifier.weight(1f))
        controls.requestPip?.let { PlayerButton(SocialGlyph.PictureInPicture, it) }
        if (state.error == null) {
            SocialIconButton(
                SocialGlyph.More,
                { state.panel = VideoPanel.Options },
                Modifier.size(48.dp).moreMotion(state.panel == VideoPanel.Options),
                label = "更多视频选项",
                tint = Color.White,
            )
        }
    }
}

@Composable
private fun VideoError(
    state: VideoOverlayState,
    onOfficialLogin: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.background(VideoErrorBackground, MaterialTheme.shapes.large).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(state.error.orEmpty(), color = Color.White, style = MaterialTheme.typography.bodyMedium)
        if (state.canRefresh) {
            MediaAction(
                if (state.refreshing) "正在刷新" else "刷新并重试",
                state::requestRefresh,
                enabled = !state.refreshing,
            )
        } else if (state.needsVerification && onOfficialLogin != null) {
            MediaAction("前往验证", onOfficialLogin)
        }
    }
}

@Composable
private fun VideoClipList(state: VideoOverlayState) {
    val colors = com.weiboreopen.app.design.LocalWeiboColors.current
    repeat(state.clipCount) { index ->
        val active = index == state.index
        Row(
            Modifier
                .fillMaxWidth()
                .semantics { selected = active }
                .clickable {
                    state.panel = null
                    state.select(index)
                }.padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = state.clipList[index].cover,
                contentDescription = null,
                modifier =
                    Modifier
                        .size(
                            64.dp,
                            44.dp,
                        ).clip(WeiboRadius.thumbnailShape)
                        .background(MediaControlsBackground),
                contentScale = ContentScale.Crop,
            )
            Text("视频 ${index + 1}", Modifier.weight(1f), color = colors.textPrimary)
            if (active) SocialIcon(SocialGlyph.Check, colors.textPrimary)
        }
    }
}

@Composable
private fun VideoProgress(
    state: VideoOverlayState,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onInteraction: (Boolean) -> Unit,
) {
    var scrubbing by remember(state.index, state.variant) { mutableStateOf<Float?>(null) }
    val duration = state.durationMs
    val displayed = scrubbing?.let { (it.toDouble() * duration).roundToLong() } ?: state.positionMs
    val progress = if (duration > 0L) (displayed.toDouble() / duration).toFloat().coerceIn(0f, 1f) else 0f

    Box(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        VideoSeekBar(
            progress = progress,
            compact = compact,
            onValueChange = {
                scrubbing = it
                onInteraction(true)
            },
            onValueChangeFinished = { released ->
                if (released) scrubbing?.let { state.seek((it.toDouble() * duration).roundToLong()) }
                scrubbing = null
                onInteraction(false)
            },
            enabled = duration > 0L && state.isSeekable,
            previewLabel = if (scrubbing != null) "${mediaTime(displayed)} / ${mediaTime(duration)}" else null,
        )
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
            Text(mediaTime(displayed), color = Color.White, style = style)
            Text("−" + mediaTime((duration - displayed).coerceAtLeast(0L)), color = Color.White, style = style)
        }
    }
}

@Composable
private fun PlayButton(state: VideoOverlayState) {
    PlayerButton(
        if (state.playWhenReady) SocialGlyph.Pause else SocialGlyph.Play,
        state::togglePlayback,
        enabled = state.variant != null,
        primary = true,
    )
}

@Composable
private fun VideoTransport(
    state: VideoOverlayState,
    controls: VideoControlActions,
) {
    Row(Modifier.fillMaxWidth().testTag("videoTransport"), verticalAlignment = Alignment.CenterVertically) {
        if (state.clipCount > 1) {
            PlayerButton(SocialGlyph.Previous, { state.select(state.index - 1) }, "上一段", enabled = state.index > 0)
        }
        PlayButton(state)
        if (state.clipCount > 1) {
            PlayerButton(
                SocialGlyph.Next,
                { state.select(state.index + 1) },
                "下一段",
                enabled = state.index + 1 < state.clipCount,
            )
        }
        Spacer(Modifier.weight(1f))
        VideoTools(state, controls)
    }
}

@Composable
private fun VideoTools(
    state: VideoOverlayState,
    controls: VideoControlActions,
) {
    val diagnostics = LocalPipDiagnostics.current
    SpeedButton(state.speed, state.speedBoostActive) {
        state.speed = nextVideoSpeed(state.speed)
        diagnostics?.event("speed_selected", "selected=${state.speed}")
        diagnostics?.sample("speed_applied")
    }
    PlayerButton(
        if (state.muted) SocialGlyph.VolumeOff else SocialGlyph.VolumeOn,
        state::toggleMute,
        label = if (state.muted) "已静音，点按取消静音" else "静音播放",
    )
    if (state.canRotate) {
        PlayerButton(
            glyph = if (controls.fullscreen) SocialGlyph.FullscreenExit else SocialGlyph.Fullscreen,
            onClick = controls.toggleFullscreen,
            label = if (controls.fullscreen) "退出全屏" else "切换全屏",
        )
    }
}

@Composable
private fun VideoPanels(
    state: VideoOverlayState,
    actions: VideoPlayerActions,
) {
    val diagnostics = LocalPipDiagnostics.current
    val toggleMute: () -> Unit = {
        diagnostics?.sample("mute_before")
        state.toggleMute()
        diagnostics?.event("mute_selected", "muted=${state.muted}")
        diagnostics?.sample("mute_after")
    }
    val catalog = state.qualities
    LaunchedEffect(catalog, state.panel, state.isDenied) {
        if (state.panel == VideoPanel.Options && !state.isDenied) {
            catalog.probe(state.clip.variants, state.manager.probe::inspect)
        }
    }
    val dismiss = { state.panel = null }
    VideoPanelHost(state.panel, state.clipCount, dismiss) { panel, onQuality ->
        when (panel) {
            VideoPanel.Clips -> VideoClipList(state)
            VideoPanel.Options ->
                VideoMenuItems(
                    state,
                    VideoOverflowActions(
                        onToggleMute = toggleMute,
                        onSave = { state.variant?.let(actions.onSaveVideo) },
                        onCast = { state.variant?.let(actions.onCastVideo) },
                    ),
                    dismiss,
                ) { onQuality(true) }
            VideoPanel.Quality ->
                state.variant?.let { current ->
                    VideoQualityCard(catalog.choices(current), current) {
                        onQuality(false)
                        if (it.url != current.url) state.changeQuality(it)
                    }
                }
        }
    }
}

private data class VideoOverflowActions(
    val onToggleMute: () -> Unit,
    val onSave: () -> Unit,
    val onCast: () -> Unit,
)

@Composable
private fun VideoMenuItems(
    state: VideoOverlayState,
    actions: VideoOverflowActions,
    onDismiss: () -> Unit,
    onQuality: () -> Unit,
) {
    val diagnostics = LocalPipDiagnostics.current
    Text(
        "播放速度",
        Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
        color = com.weiboreopen.app.design.LocalWeiboColors.current.textSecondary,
        style = MaterialTheme.typography.labelMedium,
    )
    MediaSpeedSelector(playbackSpeeds, state.speed) {
        diagnostics?.event("speed_selected", "selected=$it")
        state.speed = it
        diagnostics?.sample("speed_applied")
    }
    val current = state.variant
    if (current != null && state.qualities.choices(current).isNotEmpty()) {
        val measured = state.qualities.measured(current)
        val detail = (measured ?: current).videoQualityLabel()
        MediaOption(SocialGlyph.Settings, "清晰度", detail = detail, onClick = onQuality)
    }
    MediaOption(SocialGlyph.VolumeOff, if (state.muted) "取消静音" else "静音") {
        onDismiss()
        actions.onToggleMute()
    }
    MediaOption(SocialGlyph.Download, "保存视频", enabled = state.variant != null) {
        onDismiss()
        actions.onSave()
    }
    MediaOption(SocialGlyph.Cast, "投屏播放", enabled = state.variant != null) {
        onDismiss()
        actions.onCast()
    }
}

@Composable
internal fun VideoQualityCard(
    choices: List<Playback>,
    current: Playback,
    onReturn: (Playback) -> Unit,
) {
    choices.forEach { source ->
        val selected = source.url == current.url
        MediaOption(
            if (selected) SocialGlyph.Check else SocialGlyph.Video,
            source.videoQualityLabel(),
            isSelected = selected,
        ) { onReturn(source) }
    }
}

@Stable
private class VideoOverlayState(
    videos: List<PostMedia.Video>,
    startIndex: Int,
    private val playback: OverlayPlayback,
    private val playClip: ((Int, Playback) -> Unit)?,
    defaultMuted: Boolean,
    private val resume: VideoResume?,
    private val refreshClip: suspend (PostMedia.Video) -> PostMedia.Video?,
    private val selectVariant: (List<Playback>) -> Playback?,
) {
    private val clips = videos.toMutableList()
    private val deniedClips = mutableMapOf<Int, Boolean>()
    val manager: SingleExoPlayerManager get() = playback.manager
    val player: Player get() = playback.player
    val clipCount: Int get() = clips.size
    var panel by mutableStateOf<VideoPanel?>(null)
    val canRotate: Boolean get() = (orientationAspect ?: 0f) > 1f

    val clipList: List<PostMedia.Video> get() = clips
    var index by mutableIntStateOf(startIndex)
        private set
    var clip by mutableStateOf(videos[startIndex])
        private set
    var variant by mutableStateOf<Playback?>(null)
        private set
    var orientationAspect by mutableStateOf<Float?>(null)
        private set
    val aspect: Float get() = orientationAspect ?: DEFAULT_VIDEO_ASPECT
    var error by mutableStateOf<String?>(null)
        private set
    val isDenied: Boolean get() = index in deniedClips
    val needsVerification: Boolean get() = deniedClips[index] == true
    val canRefresh: Boolean get() = error != null && !isDenied
    var refreshing by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var playWhenReady by mutableStateOf(false)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var isSeekable by mutableStateOf(false)
        private set
    private var playbackSpeed by mutableFloatStateOf(1f)
    private var boosting by mutableStateOf(false)
    var speedBoostActive: Boolean
        get() = boosting
        set(active) {
            if (boosting == active) return
            boosting = active
            if (playback.ownsPlayback) player.setPlaybackSpeed(if (active) 2f else playbackSpeed)
        }
    var speed: Float
        get() = playbackSpeed
        set(value) {
            playbackSpeed = value
            if (playback.ownsPlayback && !speedBoostActive) player.setPlaybackSpeed(value)
        }
    var muted by mutableStateOf(defaultMuted)
        private set
    var ended by mutableStateOf(false)
        private set
    private var resumeAfterRefresh = true
    private var closed = false
    private val hasLoadedClip: Boolean get() = variant != null || error != null

    fun select(index: Int) {
        val next = clips.getOrNull(index) ?: return
        if (closed || (this.index == index && hasLoadedClip)) return
        checkpoint()
        refreshing = false
        this.index = index
        clip = next
        qualities = VideoQualities(clip.variants)
        allowAudioFallback = true
        load(selectVariant(next.variants), resume?.position(index) ?: 0L)
    }

    private fun load(
        source: Playback?,
        position: Long = 0L,
        autoPlay: Boolean = true,
    ) {
        variant = source
        orientationAspect = mediaAspect(source?.width, source?.height)
        error = null
        positionMs = position
        durationMs = 0L
        isSeekable = false
        ended = false
        val deniedVerification = deniedClips[index]
        if (deniedVerification != null) {
            playback.close()
            error = if (deniedVerification) VIDEO_VERIFICATION_MESSAGE else VIDEO_UNAVAILABLE_MESSAGE
            return
        }
        if (source == null) {
            playback.pause()
            resumeAfterRefresh = autoPlay
            error = "暂无可播放地址"
            return
        }
        val clipIndex = index
        val original = clip
        val audio = qualities.audioTrack(source)
        pairedAudio = audio != null
        val start =
            if (audio != null) {
                { manager.startPaired(source, audio) { refreshClip(original) } }
            } else {
                playClip?.let { play -> { play(clipIndex, source) } }
            }
        playback.play(
            source.url,
            position,
            autoPlay,
            start = start,
            refreshUrl = { refreshClip(original)?.let { replacementVariant(it, source)?.url } },
        )
        if (playback.ownsPlayback) {
            player.setPlaybackSpeed(if (speedBoostActive) 2f else speed)
            player.volume = if (muted) 0f else 1f
            readPlayer()
        }
    }

    fun changeQuality(next: Playback) {
        allowAudioFallback = true
        if (next != variant && playback.ownsPlayback) load(next, player.currentPosition, player.playWhenReady)
    }

    private fun rollbackQuality(): Boolean {
        val previous = qualities.lastAudible
        val current = variant
        val canRestore = allowAudioFallback && previous?.url != current?.url
        if (!canRestore || previous == null || current == null) return false
        allowAudioFallback = false
        qualities.reject(current)
        load(previous, player.currentPosition, player.playWhenReady)
        return true
    }

    fun togglePlayback() {
        if (!playback.ownsPlayback) return
        when {
            player.playbackState == Player.STATE_ENDED -> {
                seek(0L)
                player.play()
            }
            player.playWhenReady -> playback.pause()
            else -> player.play()
        }
    }

    fun seek(position: Long) {
        if (!playback.ownsPlayback || !isSeekable) return
        positionMs = position.coerceIn(0L, durationMs)
        player.seekTo(positionMs)
    }

    fun toggleMute() {
        muted = !muted
        if (playback.ownsPlayback) player.volume = if (muted) 0f else 1f
    }

    fun requestRefresh() {
        if (!closed && canRefresh) refreshing = true
    }

    suspend fun refresh() {
        val failedIndex = index
        val updated =
            runCatching { refreshClip(clip) }.getOrElse { failure ->
                if (failure is CancellationException) throw failure
                null
            }
        currentCoroutineContext().ensureActive()
        if (closed || !refreshing || index != failedIndex) return
        refreshing = false
        if (updated == null || updated.variants.isEmpty()) {
            error = "暂时无法刷新播放地址"
            return
        }
        clips[index] = updated
        clip = updated
        qualities = VideoQualities(clip.variants)
        allowAudioFallback = true
        load(replacementVariant(updated, variant), positionMs, resumeAfterRefresh)
    }

    private fun replacementVariant(
        updated: PostMedia.Video,
        prior: Playback?,
    ): Playback? =
        prior?.let(updated::rendition)
            ?: selectVariant(updated.variants)

    fun readProgress(
        failed: Boolean = false,
        checkSwitch: Boolean = false,
    ) {
        if (!playback.ownsPlayback) return
        if (checkSwitch && player.playbackState == Player.STATE_BUFFERING && !manager.evidence.value.recovering) {
            rollbackQuality()
        }
        positionMs = player.currentPosition.coerceAtLeast(0L)
        if (failed) reportFailure()
        checkpoint(force = false)
    }

    private fun reportFailure() {
        if (variant == null) return
        val failure = player.playerError ?: return
        resumeAfterRefresh = player.playWhenReady
        isPlaying = false
        if (failure.isMediaPlaybackDenied()) {
            val verify = failure.isMediaVerificationRequired()
            deniedClips[index] = verify
            error = if (verify) VIDEO_VERIFICATION_MESSAGE else VIDEO_UNAVAILABLE_MESSAGE
            playback.close()
        } else if (!rollbackQuality()) {
            error =
                if (failure.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                    "播放地址不可用"
                } else {
                    "视频暂时无法播放"
                }
            playback.pause()
        }
    }

    fun pause() {
        resumeAfterRefresh = false
        playback.pause()
    }

    fun close() {
        checkpoint()
        closed = true
        playback.close()
    }

    private fun checkpoint(force: Boolean = true) {
        if (closed || !playback.ownsPlayback) return
        if (variant != null && error == null && player.isCurrentMediaItemSeekable) {
            val finished = player.playbackState == Player.STATE_ENDED
            resume?.save(index, player.currentPosition, player.duration, finished, force)
        }
    }

    var qualities by mutableStateOf(VideoQualities())
        private set
    private var allowAudioFallback = false

    private var pairedAudio = false
    private var checkedSession = -1L

    private fun recoverAudio() {
        if (checkedSession == manager.playbackSessionId || player.playbackState != Player.STATE_READY) return
        val tracks = player.currentTracks
        val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
        val source = variant
        if (group == null || source == null) return
        val format = group.getTrackFormat((0 until group.length).first { group.isTrackSelected(it) })
        val audible = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
        qualities.playing(source.copy(width = format.width, height = format.height), audible)
        checkedSession = manager.playbackSessionId
        if (!audible && allowAudioFallback) restoreAudio(source)
    }

    private fun restoreAudio(source: Playback) {
        allowAudioFallback = false
        if (qualities.lastAudible != null && !pairedAudio) {
            load(source, player.currentPosition, player.playWhenReady)
            allowAudioFallback = true
            return
        }
        val alternatives = clip.variants.filterNot { it.url == source.url }
        val streams = alternatives.filter { it.width == null && it.height == null }
        val fallback = qualities.lastAudible ?: selectVariant(streams.ifEmpty { alternatives })
        if (fallback != null) {
            load(fallback, player.currentPosition, player.playWhenReady)
        }
    }

    private fun readPlayer() {
        readProgress()
        durationMs = player.duration.coerceAtLeast(0L)
        ended = player.playbackState == Player.STATE_ENDED
        playWhenReady = player.playWhenReady && !ended
        isPlaying = player.isPlaying
        isSeekable = player.isCurrentMediaItemSeekable
    }

    val listener: Player.Listener =
        object : Player.Listener {
            override fun onEvents(
                player: Player,
                events: Player.Events,
            ) {
                if (playback.ownsPlayback && error == null) {
                    readPlayer()
                    if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && !isPlaying) checkpoint()
                    recoverAudio()
                }
            }

            override fun onRenderedFirstFrame() {
                if (playback.ownsPlayback) {
                    val activeUrl =
                        player.currentMediaItem
                            ?.localConfiguration
                            ?.uri
                            ?.toString()
                    if (activeUrl != null) variant = variant?.copy(url = activeUrl)
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (playback.ownsPlayback) {
                    orientationAspect =
                        mediaAspect(videoSize.width * videoSize.pixelWidthHeightRatio, videoSize.height)
                            ?: orientationAspect
                }
            }
        }
}
