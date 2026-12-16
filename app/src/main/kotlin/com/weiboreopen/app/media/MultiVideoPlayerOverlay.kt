package com.weiboreopen.app.media

import android.content.pm.PackageManager
import android.content.res.Configuration
import android.util.Rational
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToLong

private const val DEFAULT_VIDEO_ASPECT = 16f / 9f
private const val PROGRESS_INTERVAL_MS = 200L
private const val CONTROLS_HIDE_DELAY_MS = 3500L
private const val VIDEO_FORBIDDEN_MESSAGE = "微博拒绝播放此视频，可返回或选择其他视频"
private val VideoErrorBackground = Color(0xF018181B)
private val VideoDarkMenuSurface = Color(0xF21C1C1F)
private val VideoMenuAccent = Color(0xFF93C5FD)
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
    val transition =
        if (useComposeTransition) {
            rememberScreenTransition(backEnabled = !inPictureInPictureMode, onClose = closeNow)
        } else {
            BackHandler(enabled = !inPictureInPictureMode, onBack = closeNow)
            null
        }
    val closeAction = transition?.let { it::close } ?: closeNow
    var isFullscreen by rememberSaveable { mutableStateOf(defaultFullscreen) }
    val fullscreen = isFullscreen && !inPictureInPictureMode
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
        VideoOverlayContent(state, Modifier.fillMaxSize())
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
    return remember(playerManager, videos, initialIndex) {
        VideoOverlayState(
            videos,
            initialIndex.coerceIn(videos.indices),
            OverlayPlayback(playerManager),
            actions.onPlayClip,
            defaultMuted,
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
        state.index,
        controls.fullscreen,
    ) {
        val canHide = controlsVisible && state.isPlaying && !state.speedBoostActive
        if (canHide && gestures.hud == null && !interacting) {
            delay(CONTROLS_HIDE_DELAY_MS)
            controlsVisible = false
        }
    }
    Box(Modifier.fillMaxSize()) {
        VideoGestureLayer(state, gestures, gesturesEnabled, controlsVisible, toggle)
        MediaChrome(controlsVisible || state.speedBoostActive || state.error != null) {
            VideoOverlayControls(
                state,
                actions,
                controls,
                Modifier.fillMaxSize().safeDrawingPadding(),
                onInteraction = { interacting = it },
            )
        }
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
                    awaitEachGesture {
                        trackVideoGesture(
                            gestures = gestures,
                            progress = { state.positionMs to state.durationMs },
                            onSeek = state::seek,
                            onTap = latestTap,
                            onSpeedBoost = { state.speedBoostActive = it },
                        )
                    }
                }
        } else {
            Modifier.clickable(onClickLabel = label, onClick = onTap)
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
    Box(modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
        SocialIconButton(
            SocialGlyph.Back,
            controls.close,
            Modifier
                .size(48.dp)
                .align(Alignment.TopStart)
                .clip(CircleShape)
                .background(MediaControlsBackground),
            tint = Color.White,
        )
        if (state.error != null) {
            VideoError(state, actions.onOfficialLogin, Modifier.align(Alignment.Center))
        } else {
            VideoSecondaryTools(state, actions, controls, onInteraction, landscape, Modifier.align(Alignment.TopEnd))
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f)))),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.clipCount > 1) VideoClipList(state)
                if (landscape) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlayButton(state)
                        VideoProgress(state, Modifier.weight(1f), onInteraction)
                        RemainingTime(state)
                    }
                } else {
                    VideoProgress(state, onInteraction = onInteraction)
                    VideoTransport(state, controls, onInteraction)
                }
            }
        }
        if (state.error != null && state.clipCount > 1) {
            VideoClipList(state, Modifier.align(Alignment.BottomCenter))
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
        } else if (state.isDenied && onOfficialLogin != null) {
            MediaAction("前往官方登录", onOfficialLogin)
        }
    }
}

@Composable
private fun VideoClipList(
    state: VideoOverlayState,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(state.index) {
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == state.index }) listState.scrollToItem(state.index)
    }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VideoTransportButton(SocialGlyph.Previous, { state.select(state.index - 1) }, enabled = state.index > 0)
        LazyRow(
            Modifier.weight(1f),
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(
                count = state.clipCount,
                key = { it },
                contentType = { "video-tab" },
            ) { index ->
                MediaAction("视频 ${index + 1}", { state.select(index) }, isSelected = state.index == index)
            }
        }
        VideoTransportButton(
            SocialGlyph.Next,
            { state.select(state.index + 1) },
            enabled = state.index < state.clipCount - 1,
        )
    }
}

@Composable
private fun VideoProgress(
    state: VideoOverlayState,
    modifier: Modifier = Modifier,
    onInteraction: (Boolean) -> Unit,
) {
    var scrubbing by remember(state.index, state.variant) { mutableStateOf<Float?>(null) }
    val duration = state.durationMs
    val displayed = scrubbing?.let { (it.toDouble() * duration).roundToLong() } ?: state.positionMs
    val progress = if (duration > 0L) (displayed.toDouble() / duration).toFloat().coerceIn(0f, 1f) else 0f

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VideoSeekBar(
            progress = progress,
            onValueChange = {
                scrubbing = it
                onInteraction(true)
            },
            onValueChangeFinished = {
                scrubbing?.let { state.seek((it.toDouble() * duration).roundToLong()) }
                scrubbing = null
                onInteraction(false)
            },
            enabled = duration > 0L && state.isSeekable,
            modifier = Modifier.weight(1f),
            previewLabel = if (scrubbing != null) "${mediaTime(displayed)} / ${mediaTime(duration)}" else null,
        )
    }
}

@Composable
private fun RemainingTime(state: VideoOverlayState) {
    Text(
        "-" + mediaTime((state.durationMs - state.positionMs).coerceAtLeast(0L)),
        color = Color.White,
        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
        maxLines = 1,
    )
}

@Composable
private fun PlayButton(state: VideoOverlayState) {
    SocialIconButton(
        if (state.playWhenReady) SocialGlyph.Pause else SocialGlyph.Play,
        state::togglePlayback,
        enabled = state.variant != null,
        tint = Color.White,
    )
}

@Composable
private fun VideoTransport(
    state: VideoOverlayState,
    controls: VideoControlActions,
    onInteraction: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth().testTag("videoTransport"), verticalAlignment = Alignment.CenterVertically) {
        PlayButton(state)
        Box(Modifier.weight(1f)) { RemainingTime(state) }
        VideoTools(state, controls, onInteraction)
    }
}

@Composable
private fun VideoTools(
    state: VideoOverlayState,
    controls: VideoControlActions,
    onInteraction: (Boolean) -> Unit,
) {
    VideoSpeed(state, onInteraction)
    SocialIconButton(
        if (state.muted) SocialGlyph.VolumeOff else SocialGlyph.VolumeOn,
        state::toggleMute,
        label = if (state.muted) "已静音，点按取消静音" else "静音播放",
        tint = Color.White,
    )
    SocialIconButton(
        glyph = if (controls.fullscreen) SocialGlyph.FullscreenExit else SocialGlyph.Fullscreen,
        onClick = controls.toggleFullscreen,
        label = if (controls.fullscreen) "退出全屏" else "切换全屏",
        tint = Color.White,
    )
    controls.requestPip?.let { SocialIconButton(SocialGlyph.PictureInPicture, it, tint = Color.White) }
}

@Composable
private fun VideoSecondaryTools(
    state: VideoOverlayState,
    actions: VideoPlayerActions,
    controls: VideoControlActions,
    onInteraction: (Boolean) -> Unit,
    landscape: Boolean,
    modifier: Modifier = Modifier,
) {
    val diagnostics = LocalPipDiagnostics.current
    var menuOpen by remember { mutableStateOf(false) }
    val toggleMute: () -> Unit = {
        diagnostics?.sample("mute_before")
        state.toggleMute()
        diagnostics?.event("mute_selected", "muted=${state.muted}")
        diagnostics?.sample("mute_after")
    }
    Row(
        modifier = modifier.background(MediaControlsBackground, CircleShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (landscape) VideoTools(state, controls, onInteraction)
        Box {
            SocialIconButton(
                glyph = SocialGlyph.More,
                onClick = {
                    menuOpen = true
                    onInteraction(true)
                },
                modifier = Modifier.size(48.dp),
                label = "更多视频选项",
                tint = Color.White,
            )
            VideoOverflowMenu(
                expanded = menuOpen,
                state = state,
                onDismiss = {
                    menuOpen = false
                    onInteraction(false)
                },
                actions =
                    VideoOverflowActions(
                        onToggleMute = toggleMute,
                        onRequestPip = controls.requestPip,
                        onSave = { state.variant?.let(actions.onSaveVideo) },
                        onCast = { state.variant?.let(actions.onCastVideo) },
                    ),
            )
        }
    }
}

private data class VideoOverflowActions(
    val onToggleMute: () -> Unit,
    val onRequestPip: (() -> Unit)?,
    val onSave: () -> Unit,
    val onCast: () -> Unit,
)

@Composable
private fun VideoOverflowMenu(
    expanded: Boolean,
    state: VideoOverlayState,
    onDismiss: () -> Unit,
    actions: VideoOverflowActions,
) {
    if (!expanded) return
    val diagnostics = LocalPipDiagnostics.current
    MediaOptionsSheet(onDismiss) {
        MediaSpeedSelector(playbackSpeeds, state.speed) {
            diagnostics?.event("speed_selected", "selected=$it")
            state.speed = it
            diagnostics?.sample("speed_applied")
        }
        VideoSheetQuality(state)
        MediaOption(SocialGlyph.VolumeOff, if (state.muted) "取消静音" else "静音") {
            onDismiss()
            actions.onToggleMute()
        }
        actions.onRequestPip?.let { pip ->
            MediaOption(SocialGlyph.PictureInPicture, "画中画") {
                onDismiss()
                pip()
            }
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
}

@Composable
private fun VideoSheetQuality(state: VideoOverlayState) {
    val current = state.variant ?: return
    val variants = state.clip.variants
    if (variants.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    MediaOption(SocialGlyph.Settings, "清晰度", detail = playbackLabel(current.quality, current.height)) {
        open = !open
    }
    if (open) {
        variants.forEach { variant ->
            val selected =
                variant.url == current.url ||
                    (
                        variants.none { it.url == current.url } &&
                            variant.quality == current.quality &&
                            variant.height == current.height
                    )
            MediaOption(
                if (selected) SocialGlyph.Check else SocialGlyph.Video,
                playbackLabel(variant.quality, variant.height),
                isSelected = selected,
            ) {
                open = false
                if (!selected) state.changeQuality(variant)
            }
        }
    }
}

@Composable
private fun VideoTransportButton(
    glyph: SocialGlyph,
    onClick: () -> Unit,
    enabled: Boolean,
    primary: Boolean = false,
) {
    SocialIconButton(
        glyph,
        onClick,
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(if (primary) Color.White else MediaControlsBackground),
        enabled = enabled,
        tint = if (primary) Color.Black else Color.White,
    )
}

@Composable
private fun VideoSpeed(
    state: VideoOverlayState,
    onInteraction: (Boolean) -> Unit,
) {
    val diagnostics = LocalPipDiagnostics.current
    val label = if (state.speedBoostActive) "2×" else "${state.speed}×"
    var expanded by remember { mutableStateOf(false) }
    Box {
        val dismiss = {
            expanded = false
            onInteraction(false)
        }
        MediaAction(
            label,
            {
                expanded = true
                onInteraction(true)
            },
            modifier = Modifier.boostRing(state.speedBoostActive).semantics { contentDescription = "倍速 $label" },
            quiet = true,
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = dismiss,
            containerColor = VideoDarkMenuSurface,
            shape = RoundedCornerShape(14.dp),
        ) {
            for (item in playbackSpeeds) {
                val isSelected = item == state.speed
                DropdownMenuItem(
                    text = {
                        Text(
                            "$item×",
                            color = if (isSelected) VideoMenuAccent else Color.White,
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        )
                    },
                    onClick = {
                        dismiss()
                        state.speed = item
                        diagnostics?.event("speed_selected", "selected=$item")
                        diagnostics?.sample("speed_applied")
                    },
                    modifier =
                        Modifier.semantics {
                            role = Role.RadioButton
                            selected = isSelected
                        },
                    trailingIcon =
                        if (isSelected) {
                            { SocialIcon(SocialGlyph.Check, VideoMenuAccent, Modifier.size(16.dp)) }
                        } else {
                            null
                        },
                )
            }
        }
    }
}

@Stable
private class VideoOverlayState(
    videos: List<PostMedia.Video>,
    startIndex: Int,
    private val playback: OverlayPlayback,
    private val playClip: ((Int, Playback) -> Unit)?,
    defaultMuted: Boolean,
    private val refreshClip: suspend (Int) -> PostMedia.Video?,
    private val selectVariant: (List<Playback>) -> Playback?,
) {
    private val clips = videos.toMutableList()
    private val forbiddenClips = mutableSetOf<Int>()
    val manager: SingleExoPlayerManager get() = playback.manager
    val player: Player get() = playback.player
    val clipCount: Int get() = clips.size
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
    val isDenied: Boolean get() = index in forbiddenClips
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
        refreshing = false
        this.index = index
        clip = next
        allowAudioFallback = true
        load(selectVariant(next.variants))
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
        if (index in forbiddenClips) {
            playback.close()
            error = VIDEO_FORBIDDEN_MESSAGE
            return
        }
        if (source == null) {
            playback.pause()
            resumeAfterRefresh = autoPlay
            error = "暂无可播放地址"
            return
        }
        val clipIndex = index
        val start = playClip?.let { play -> { play(clipIndex, source) } }
        playback.play(
            source.url,
            position,
            autoPlay,
            start = start,
            refreshUrl = { refreshClip(clipIndex)?.let { replacementVariant(it, source)?.url } },
        )
        if (playback.ownsPlayback) {
            player.setPlaybackSpeed(if (speedBoostActive) 2f else speed)
            player.volume = if (muted) 0f else 1f
            readPlayer()
        }
    }

    fun changeQuality(next: Playback) {
        allowAudioFallback = false
        if (next != variant && playback.ownsPlayback) load(next, player.currentPosition, player.playWhenReady)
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
            runCatching { refreshClip(failedIndex) }.getOrElse { failure ->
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
        load(replacementVariant(updated, variant), positionMs, resumeAfterRefresh)
    }

    private fun replacementVariant(
        updated: PostMedia.Video,
        prior: Playback?,
    ): Playback? =
        updated.variants.firstOrNull { it.quality == prior?.quality && it.height == prior?.height }
            ?: selectVariant(updated.variants)

    fun readProgress(failed: Boolean = false) {
        if (!playback.ownsPlayback) return
        positionMs = player.currentPosition.coerceAtLeast(0L)
        if (failed) reportFailure()
    }

    private fun reportFailure() {
        if (variant == null) return
        val failure = player.playerError ?: return
        resumeAfterRefresh = player.playWhenReady
        isPlaying = false
        if (failure.isMediaPlaybackDenied()) {
            forbiddenClips += index
            error = VIDEO_FORBIDDEN_MESSAGE
            playback.close()
        } else {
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
        closed = true
        playback.close()
    }

    private var allowAudioFallback = false

    private fun recoverAudio() {
        if (!allowAudioFallback || player.playbackState != Player.STATE_READY) return
        val tracks = player.currentTracks
        val videoSelected = tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
        allowAudioFallback = false
        if (!videoSelected || tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) return
        val alternatives = clip.variants.filterNot { it.url == variant?.url }
        val streams = alternatives.filter { it.width == null && it.height == null }
        selectVariant(streams.ifEmpty { alternatives })?.let { load(it, player.currentPosition, player.playWhenReady) }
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
