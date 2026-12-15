package com.weiboreopen.app.media

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Scale
import com.weiboreopen.app.BuildConfig
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.ScreenTransition
import com.weiboreopen.app.design.SyncDialogSystemBars
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.design.rememberScreenTransition
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.SingleExoPlayerManager
import com.weiboreopen.core.isMediaPlaybackDenied
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private const val DOUBLE_TAP_ZOOM = 2.5f
private const val MAX_IMAGE_DECODE_EDGE = 3072
private const val DISMISS_DRAG_DISTANCE_FRACTION = 0.42f
private const val DISMISS_HORIZONTAL_DAMPING = 0.85f
private const val DISMISS_UPWARD_RESISTANCE = 0.25f
private const val DISMISS_SCALE_DROP = 0.34f
private const val DISMISS_EXIT_SCALE_DROP = 0.18f
private const val DISMISS_BACKDROP_FADE = 0.88f
private const val DISMISS_CONTROLS_FADE_RATE = 4.5f
private const val DISMISS_MAX_CORNER_DP = 20f
private const val DISMISS_CORNER_EPSILON = 0.5f
private const val DISMISS_EXIT_TRAVEL_FRACTION = 0.28f
private const val DISMISS_EXIT_MIN_FRACTION = 0.55f
private val DismissThreshold = 96.dp
private val DismissFlingMinDistance = 36.dp
private val DismissFlingVelocity = 720.dp

/** [initialIndex] indexes [pictures], including LivePhotos. The caller owns overlay navigation. */
@Suppress("LongParameterList") // Public options are individually defaulted for source compatibility.
@Composable
fun FullScreenImageViewer(
    pictures: List<PostMedia.Picture>,
    initialIndex: Int,
    playerManager: SingleExoPlayerManager,
    actions: ImageViewerActions,
    modifier: Modifier = Modifier,
    tapToDismiss: Boolean = false,
    dragToDismiss: Boolean = true,
    onRefreshLivePhoto: (suspend (Int) -> String?)? = null,
) {
    if (pictures.isEmpty()) return
    SyncDialogSystemBars(darkBackground = true)
    val pager = rememberPagerState(initialPage = initialIndex.coerceIn(pictures.indices)) { pictures.size }
    val live = rememberViewerLivePhoto(playerManager, pager, pictures, onRefreshLivePhoto)
    val finishImmediately = {
        live.stop()
        actions.onClose()
    }
    val transition = rememberScreenTransition(onClose = finishImmediately)
    var closingDuringScroll by remember { mutableStateOf(false) }
    val close = {
        if (pager.isScrollInProgress) closingDuringScroll = true
        transition.close()
    }

    val current = pictures[pager.currentPage.coerceIn(pictures.indices)]
    val reduced = rememberReducedMotion()
    val dismissal = rememberViewerDismissal(reduced)
    val flight = rememberViewerFlight(transition, pager, current.url, reduced || closingDuringScroll)
    val viewportHeight = flight.window.height
    val options =
        ViewerOptions(tapToDismiss, dragToDismiss, reduced, flight, close) {
            dismissal.commitDismiss(viewportHeight, it, finishImmediately)
        }
    LivePhotoLifecycle(live, pager, pictures)

    Box(
        modifier =
            transition
                .transform(modifier.fillMaxSize()) { flight.tile != null }
                .onSizeChanged(flight.window::resize)
                .drawBehind {
                    drawRect(Color.Black.copy(alpha = flight.progress * dismissal.backdropAlpha(viewportHeight)))
                },
    ) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { index ->
            ImageViewerPage(
                picture = pictures[index],
                live = live.takeIf { pager.currentPage == index && !pager.isScrollInProgress },
                dismissal = dismissal,
                options = options,
                modifier = Modifier.fillMaxSize(),
            )
        }
        MediaChrome(dismissal.controlsVisible) {
            ViewerControls(
                page = pager,
                picture = current,
                live = live,
                actions = actions.copy(onClose = close),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = flight.chrome * dismissal.controlsAlpha(viewportHeight) }
                        .safeDrawingPadding(),
                onSaveAll = actions.onSaveAllImages?.takeIf { pictures.size > 1 }?.let { save -> { save(pictures) } },
            )
        }
    }
}

@Composable
private fun rememberViewerFlight(
    transition: ScreenTransition,
    pager: PagerState,
    url: String,
    disableShared: Boolean,
): ImageFlight {
    // Predictive back can start without a click. Keep its fallback even if the pager settles mid-exit.
    val fullyVisible by remember(transition) { derivedStateOf { transition.visibility == 1f } }
    val scrolling = pager.isScrollInProgress
    val startedDuringScroll = remember(fullyVisible) { !fullyVisible && scrolling }
    val sharedCloseActive = !disableShared && !scrolling && !startedDuringScroll
    return rememberImageFlight(transition, pager.currentPage, url, reduced = !sharedCloseActive)
}

@Composable
internal fun MediaChrome(
    visible: Boolean,
    content: @Composable () -> Unit,
) {
    val fade = if (rememberReducedMotion()) snap<Float>() else Motion.FadeFast
    AnimatedVisibility(visible, enter = fadeIn(fade), exit = fadeOut(fade)) { content() }
}

@Composable
private fun rememberViewerLivePhoto(
    manager: SingleExoPlayerManager,
    pager: PagerState,
    pictures: List<PostMedia.Picture>,
    onRefresh: (suspend (Int) -> String?)?,
): ViewerLivePhoto {
    val latestPictures by rememberUpdatedState(pictures)
    val latestRefresh by rememberUpdatedState(onRefresh)
    return remember(manager, pager) {
        ViewerLivePhoto(OverlayPlayback(manager)) { url ->
            val index = pager.settledPage
            val refresh = latestRefresh
            if (refresh != null && latestPictures.getOrNull(index)?.livePhoto == url) {
                suspend { refresh(index) }
            } else {
                null
            }
        }
    }
}

@Composable
private fun LivePhotoLifecycle(
    live: ViewerLivePhoto,
    pager: PagerState,
    pictures: List<PostMedia.Picture>,
) {
    DisposableEffect(live) {
        live.player.addListener(live)
        onDispose {
            live.player.removeListener(live)
            live.stop()
        }
    }
    LaunchedEffect(live) {
        live.manager.evidence.collect { evidence ->
            if (evidence.failed) live.reportFailure()
        }
    }
    LaunchedEffect(live, pager.settledPage, pager.isScrollInProgress) {
        live.stop()
        if (!pager.isScrollInProgress) {
            pictures.getOrNull(pager.settledPage)?.livePhoto?.let { live.start(it) }
        }
    }
    PauseMediaOnStop(live::stop)
}

private val ViewerMenuSurface = Color(0xF21C1C1F)
private val ViewerChipSurface = Color(0x33FFFFFF)

@Composable
private fun ViewerControls(
    page: PagerState,
    picture: PostMedia.Picture,
    live: ViewerLivePhoto,
    actions: ImageViewerActions,
    modifier: Modifier = Modifier,
    onSaveAll: (() -> Unit)? = null,
) {
    Box(modifier.padding(12.dp)) {
        ViewerTopBar(page, picture, actions, onSaveAll, Modifier.align(Alignment.TopCenter))
        if (!page.isScrollInProgress) {
            picture.livePhoto?.let { url ->
                if (live.isForbidden(url)) {
                    LivePhotoDenial(actions.onOfficialLogin, Modifier.align(Alignment.TopEnd))
                }
            }
        }
        ViewerBottomCapsule(
            picture = picture,
            live = live,
            scrolling = page.isScrollInProgress,
            onSave = { actions.onSaveOriginal(picture) },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun ViewerTopBar(
    page: PagerState,
    picture: PostMedia.Picture,
    actions: ImageViewerActions,
    onSaveAll: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val hasLive = picture.livePhoto != null
    Box(modifier.fillMaxWidth()) {
        SocialIconButton(
            glyph = SocialGlyph.Back,
            onClick = actions.onClose,
            modifier =
                Modifier
                    .size(
                        48.dp,
                    ).align(Alignment.CenterStart)
                    .clip(CircleShape)
                    .background(MediaControlsBackground),
            label = "关闭",
            tint = Color.White,
        )
        if (page.pageCount > 1 || hasLive) {
            Row(
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .background(MediaControlsBackground, CircleShape)
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${page.currentPage + 1} / ${page.pageCount}",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = Color.White,
                )
                if (hasLive) {
                    Text(
                        text = "· LIVE",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White.copy(alpha = 0.8f),
                    )
                }
            }
        }
        ImageViewerOverflow(page.pageCount, picture, actions, onSaveAll, Modifier.align(Alignment.CenterEnd))
    }
}

@Composable
private fun ImageViewerOverflow(
    pageCount: Int,
    picture: PostMedia.Picture,
    actions: ImageViewerActions,
    onSaveAll: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Box(modifier) {
        SocialIconButton(
            glyph = SocialGlyph.More,
            onClick = { open = true },
            modifier = Modifier.size(48.dp).clip(CircleShape).background(MediaControlsBackground),
            label = "更多图片选项",
            tint = Color.White,
        )
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = ViewerMenuSurface,
            shape = RoundedCornerShape(14.dp),
        ) {
            onSaveAll?.let { saveAll ->
                ViewerDarkMenuItem(SocialGlyph.Download, "保存全部 $pageCount 张") {
                    open = false
                    saveAll()
                }
            }
            ViewerDarkMenuItem(SocialGlyph.Share, "系统分享") {
                open = false
                actions.onShare(picture)
            }
            ViewerDarkMenuItem(SocialGlyph.Copy, "复制图片链接") {
                open = false
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("图片链接", picture.url)))
                }
            }
        }
    }
}

@Composable
private fun ViewerDarkMenuItem(
    glyph: SocialGlyph,
    label: String,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge) },
        leadingIcon = { SocialIcon(glyph, Color.White.copy(alpha = 0.85f), Modifier.size(18.dp)) },
        onClick = onClick,
    )
}

@Composable
private fun ViewerBottomCapsule(
    picture: PostMedia.Picture,
    live: ViewerLivePhoto,
    scrolling: Boolean,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val saveOriginal = com.weiboreopen.app.design.LocalReaderStyle.current.mediaReading.pictures.saveOriginal
    val liveUrl = picture.livePhoto?.takeIf { !scrolling && !live.isForbidden(it) }
    Row(
        modifier =
            modifier
                .background(MediaControlsBackground, CircleShape)
                .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        liveUrl?.let { LivePhotoAction(live, it) }
        Box(
            Modifier
                .defaultMinSize(minHeight = 40.dp)
                .clip(CircleShape)
                .background(ViewerChipSurface)
                .clickable(role = Role.Button, onClick = onSave)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (saveOriginal) "原图" else "标清",
                color = Color.White,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            )
        }
        SocialIconButton(
            glyph = SocialGlyph.Download,
            onClick = onSave,
            modifier = Modifier.size(44.dp).clip(CircleShape),
            label = if (saveOriginal) "保存原图" else "保存图片",
            tint = Color.White,
        )
    }
}

@Composable
private fun LivePhotoAction(
    live: ViewerLivePhoto,
    url: String,
    modifier: Modifier = Modifier,
) {
    val label = if (live.failed) "LIVE 重试" else "LIVE"
    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .background(if (live.playing) Color.White else MediaControlsBackground, CircleShape)
                .semantics {
                    role = Role.Button
                    stateDescription = if (live.playing) "动态照片播放中" else "动态照片"
                    onClick(label = if (live.playing) "暂停动态照片" else "播放动态照片") {
                        live.toggle(url)
                        true
                    }
                }.pointerInput(live, url) {
                    awaitEachGesture {
                        awaitFirstDown().consume()
                        val completed =
                            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                waitForUpOrCancellation()?.let { up ->
                                    up.consume()
                                    live.toggle(url)
                                }
                                true
                            }
                        if (completed == null) {
                            val held = live.start(url, loop = true)
                            try {
                                waitForUpOrCancellation()?.consume()
                            } finally {
                                held?.let(live::endHold)
                            }
                        }
                    }
                }.padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (live.playing) Color.Black else Color.White,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun LivePhotoDenial(
    onOfficialLogin: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.padding(top = 48.dp),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "微博拒绝播放此动态照片，可继续查看静态图片",
            Modifier.background(MediaControlsBackground, CircleShape).padding(horizontal = 12.dp, vertical = 8.dp),
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
        )
        onOfficialLogin?.let { MediaAction("前往官方登录", it) }
    }
}

private data class ViewerOptions(
    val tapToDismiss: Boolean,
    val dragToDismiss: Boolean,
    val reducedMotion: Boolean,
    val flight: ImageFlight,
    val close: () -> Unit,
    val commitDragClose: (Float) -> Unit,
)

private data class DismissThresholds(
    val distancePx: Float,
    val flingMinDistancePx: Float,
    val flingVelocityPx: Float,
)

@Composable
private fun rememberDismissThresholds(): DismissThresholds {
    val density = LocalDensity.current
    return remember(density) {
        with(density) {
            DismissThresholds(
                distancePx = DismissThreshold.toPx(),
                flingMinDistancePx = DismissFlingMinDistance.toPx(),
                flingVelocityPx = DismissFlingVelocity.toPx(),
            )
        }
    }
}

@Composable
private fun ImageViewerPage(
    picture: PostMedia.Picture,
    live: ViewerLivePhoto?,
    dismissal: ViewerDismissal,
    options: ViewerOptions,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val thresholds = rememberDismissThresholds()
    val latestClose by rememberUpdatedState(options.close)
    val latestCommit by rememberUpdatedState(options.commitDragClose)
    val latestReduced by rememberUpdatedState(options.reducedMotion)
    val zoom = remember(picture.url, scope) { ImageZoom(scope) { latestReduced } }
    val active = live != null
    val flight = options.flight.takeIf { active }
    LaunchedEffect(active) { if (!active) zoom.reset() }

    Box(
        modifier =
            modifier
                .graphicsLayer {
                    val frame = flight?.frame(size, zoom)
                    clip = frame != null || zoom.scale > MINIMUM_ZOOM
                    shape = frame ?: RectangleShape
                }.onSizeChanged {
                    if (zoom.viewport.width == 0f) zoom.aspect = flight?.tile?.aspect ?: zoom.aspect
                    zoom.viewport = MediaSize(it.width.toFloat(), it.height.toFloat())
                }.pointerInput(zoom, dismissal, thresholds, options.dragToDismiss) {
                    awaitEachGesture {
                        val config = ImageGestureConfig(thresholds, options.dragToDismiss) { latestCommit(it) }
                        trackImageGesture(zoom, dismissal, config)
                    }
                }.viewerTapGestures(zoom, dismissal, options.tapToDismiss, live, picture.livePhoto) { latestClose() },
    ) {
        Box(imagePageTransform(zoom, dismissal, options.flight.window.height, flight)) {
            var outputReady = false
            if (live?.playing == true) {
                val evidence by live.manager.evidence.collectAsState()
                outputReady = evidence.videoOutputReady
                MediaVideoSurface(live.manager, live.aspect ?: zoom.aspect, Modifier.fillMaxSize())
            }
            ViewerPicture(
                picture = picture,
                zoom = zoom,
                preview = flight?.tile,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (outputReady) 0f else 1f },
            )
        }
    }
}

private fun imagePageTransform(
    zoom: ImageZoom,
    dismissal: ViewerDismissal,
    viewportHeight: Float,
    flight: ImageFlight?,
): Modifier =
    Modifier.fillMaxSize().graphicsLayer {
        val frame = flight?.frame(size, zoom)
        val p = flight?.progress ?: 1f
        val offset = zoom.boundedOffset
        val dismissScale = dismissal.contentScale(viewportHeight)
        val cornerDp = dismissal.contentCornerDp(viewportHeight)
        scaleX = (frame?.scale ?: zoom.scale) * dismissScale
        scaleY = scaleX
        translationX = (frame?.translation?.x ?: 0f) + offset.x * p + dismissal.offsetX.value
        translationY = (frame?.translation?.y ?: 0f) + offset.y * p + dismissal.translationY
        alpha = dismissal.contentAlpha()
        clip = zoom.scale <= MINIMUM_ZOOM && cornerDp > DISMISS_CORNER_EPSILON
        if (clip) shape = RoundedCornerShape(cornerDp.dp)
    }

private fun Modifier.viewerTapGestures(
    zoom: ImageZoom,
    dismissal: ViewerDismissal,
    tapToDismiss: Boolean,
    live: ViewerLivePhoto?,
    url: String?,
    onClose: () -> Unit,
): Modifier =
    pointerInput(zoom, dismissal, tapToDismiss, live, url) {
        var press: LiveHoldPress? = null
        val onHold: ((Offset) -> Unit)? =
            if (live != null && url != null) {
                { press?.let { it.token = live.start(url, loop = true) } }
            } else {
                null
            }
        detectTapGestures(
            onPress = {
                val current = LiveHoldPress()
                press = current
                try {
                    tryAwaitRelease()
                } finally {
                    current.token?.let { live?.endHold(it) }
                    if (press === current) press = null
                }
            },
            onLongPress = onHold,
            onTap = {
                if (tapToDismiss && zoom.scale == MINIMUM_ZOOM) {
                    onClose()
                } else {
                    dismissal.toggleControls()
                }
            },
            onDoubleTap = zoom::toggle,
        )
    }

@Composable
private fun ViewerPicture(
    picture: PostMedia.Picture,
    zoom: ImageZoom,
    preview: ThumbnailTile?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val viewport = zoom.viewport
    if (viewport.width <= 0f || viewport.height <= 0f) return
    var failed by remember(picture.url) { mutableStateOf(false) }
    val request =
        remember(context, picture.url, viewport) {
            ImageRequest
                .Builder(context)
                .data(picture.url)
                .apply { preview?.previewKey?.let { placeholderMemoryCacheKey(it) } }
                .size(decodeEdge(viewport.width), decodeEdge(viewport.height))
                .scale(Scale.FIT)
                .build()
        }
    Box(modifier, contentAlignment = Alignment.Center) {
        AsyncImage(
            model = request,
            contentDescription = "全屏图片",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
            onError = { failed = true },
            onSuccess = { state ->
                failed = false
                val image = state.result.image
                zoom.aspect = mediaAspect(image.width, image.height) ?: 1f
            },
        )
        if (failed) Text("图片暂时无法加载", color = Color.White)
    }
}

private fun decodeEdge(edge: Float): Int = (edge * DOUBLE_TAP_ZOOM).roundToInt().coerceIn(1, MAX_IMAGE_DECODE_EDGE)

@Composable
private fun rememberViewerDismissal(reduced: Boolean): ViewerDismissal {
    val scope = rememberCoroutineScope()
    return remember(scope, reduced) { ViewerDismissal(scope, reduced) }
}

@Stable
internal class ViewerDismissal(
    private val scope: CoroutineScope,
    private val reduced: Boolean,
) {
    val offsetX = Animatable(0f)
    private val offsetY = Animatable(0f)
    private var directY by mutableFloatStateOf(0f)
    val translationY get() = if (reduced) directY else offsetY.value
    private val exitProgress = Animatable(0f)
    var dismissing by mutableStateOf(false)
        private set
    var controlsVisible by mutableStateOf(true)
        private set

    fun toggleControls() {
        controlsVisible = !controlsVisible
    }

    private fun progress(viewportHeight: Float): Float {
        if (reduced) return 0f
        val span = (viewportHeight * DISMISS_DRAG_DISTANCE_FRACTION).coerceAtLeast(1f)
        return (abs(offsetY.value) / span).coerceIn(0f, 1f)
    }

    fun backdropAlpha(viewportHeight: Float): Float =
        ((1f - progress(viewportHeight) * DISMISS_BACKDROP_FADE) * (1f - exitProgress.value)).coerceIn(0f, 1f)

    fun controlsAlpha(viewportHeight: Float): Float =
        ((1f - progress(viewportHeight) * DISMISS_CONTROLS_FADE_RATE) * (1f - exitProgress.value)).coerceIn(0f, 1f)

    fun contentScale(viewportHeight: Float): Float =
        (1f - progress(viewportHeight) * DISMISS_SCALE_DROP) * (1f - exitProgress.value * DISMISS_EXIT_SCALE_DROP)

    fun contentCornerDp(viewportHeight: Float): Float =
        (progress(viewportHeight) * DISMISS_MAX_CORNER_DP).coerceIn(0f, DISMISS_MAX_CORNER_DP)

    fun contentAlpha(): Float = (1f - exitProgress.value).coerceIn(0f, 1f)

    fun drag(
        pan: Offset,
        totalY: Float,
    ) {
        if (dismissing) return
        if (reduced) {
            directY = totalY
            return
        }
        val nextX = offsetX.value + pan.x * DISMISS_HORIZONTAL_DAMPING
        val nextY = offsetY.value + if (offsetY.value + pan.y < 0f) pan.y * DISMISS_UPWARD_RESISTANCE else pan.y
        scope.launch {
            offsetX.snapTo(nextX)
            offsetY.snapTo(nextY)
        }
    }

    fun restore() {
        if (dismissing) return
        if (reduced) {
            directY = 0f
            return
        }
        scope.launch {
            val spec = Motion.Expressive.spec<Float>()
            coroutineScope {
                launch { offsetX.animateTo(0f, spec) }
                launch { offsetY.animateTo(0f, spec) }
            }
        }
    }

    fun commitDismiss(
        viewportHeight: Float,
        velocityY: Float,
        onFinished: () -> Unit,
    ) {
        if (dismissing) return
        dismissing = true
        if (reduced) {
            onFinished()
            return
        }
        scope.launch {
            val targetY =
                maxOf(
                    offsetY.value + viewportHeight * DISMISS_EXIT_TRAVEL_FRACTION,
                    viewportHeight * DISMISS_EXIT_MIN_FRACTION,
                )
            val exitSpec = Motion.Expressive.spec<Float>()
            val velocity = velocityY / (targetY - offsetY.value).coerceAtLeast(1f)
            coroutineScope {
                launch { offsetY.animateTo(targetY, exitSpec, initialVelocity = velocityY) }
                launch { exitProgress.animateTo(1f, exitSpec, initialVelocity = velocity) }
            }
            onFinished()
        }
    }
}

@Stable
internal class ImageZoom(
    private val scope: CoroutineScope,
    private val reduced: () -> Boolean,
) {
    private var animation: Job? = null
    private var zoomingIn = false
    private var anchored by mutableStateOf(false)
    var aspect by mutableFloatStateOf(1f)
    var viewport by mutableStateOf(MediaSize(0f, 0f))
    var scale by mutableFloatStateOf(MINIMUM_ZOOM)
        private set
    private var offset by mutableStateOf(MediaOffset(0f, 0f))

    // Clamp to the fitted picture itself so letterboxing never moves the tapped pixel.
    val boundedOffset: MediaOffset
        get() {
            val fitted = fitMediaSize(viewport, aspect)
            return clampPan(offset, scale, fitted, if (anchored) fitted else viewport)
        }

    fun toggle(anchor: Offset) {
        zoomingIn = if (animation?.isActive == true) !zoomingIn else scale == MINIMUM_ZOOM
        animation?.cancel()
        val start = scale
        val from = boundedOffset
        val target = if (zoomingIn) DOUBLE_TAP_ZOOM else MINIMUM_ZOOM
        if (zoomingIn) anchored = true
        val to = if (zoomingIn) anchoredOffset(target, anchor, Offset.Zero) else MediaOffset(0f, 0f)
        if (reduced()) {
            finishZoom(target, to)
        } else {
            animation =
                scope.launch {
                    Animatable(0f).animateTo(1f, Motion.Standard.spec()) {
                        val fraction = value.coerceIn(0f, 1f)
                        scale = start + (target - start) * fraction
                        offset = MediaOffset(from.x + (to.x - from.x) * fraction, from.y + (to.y - from.y) * fraction)
                    }
                    finishZoom(target, to)
                }
        }
    }

    private fun finishZoom(
        target: Float,
        position: MediaOffset,
    ) {
        scale = target
        offset = position
        anchored = target > MINIMUM_ZOOM
    }

    fun transform(
        factor: Float,
        anchor: Offset,
        pan: Offset,
    ) {
        animation?.cancel()
        val target = clampZoom(scale * factor)
        offset = anchoredOffset(target, anchor, pan)
        scale = target
        if (scale == MINIMUM_ZOOM) anchored = false
        offset = boundedOffset
    }

    private fun anchoredOffset(
        target: Float,
        anchor: Offset,
        pan: Offset,
    ): MediaOffset {
        val relative = target / scale
        val current = boundedOffset
        val anchorX = anchor.x - viewport.width / 2f
        val anchorY = anchor.y - viewport.height / 2f
        return MediaOffset(
            x = current.x * relative + anchorX * (1f - relative) + pan.x,
            y = current.y * relative + anchorY * (1f - relative) + pan.y,
        )
    }

    fun reset() {
        animation?.cancel()
        finishZoom(MINIMUM_ZOOM, MediaOffset(0f, 0f))
    }
}

private enum class ImageGesture { Pager, Transform, Dismiss }

private data class ImageGestureConfig(
    val thresholds: DismissThresholds,
    val dragToDismiss: Boolean,
    val onCommitClose: (Float) -> Unit,
)

private suspend fun AwaitPointerEventScope.trackImageGesture(
    zoom: ImageZoom,
    dismissal: ViewerDismissal,
    config: ImageGestureConfig,
) {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    if (dismissal.dismissing) return
    val touchSlop = viewConfiguration.touchSlop
    var total = Offset.Zero
    var gesture: ImageGesture? = null
    var committed = false
    val velocityTracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
    try {
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pan = event.calculatePan()
            total += pan
            gesture = gesture ?: classifyGesture(event, total, zoom.scale, touchSlop, config.dragToDismiss)
            recordDismissSample(gesture, event, down.id, velocityTracker)
            event.applyImageGesture(gesture, pan, zoom, dismissal, total.y)
        } while (event.changes.any { it.pressed })
        val velocityY = velocityTracker.calculateVelocity().y
        committed =
            shouldCommitDismiss(
                gesture = gesture,
                dragY = total.y,
                velocityY = velocityY,
                thresholds = config.thresholds,
            )
        if (committed) config.onCommitClose(velocityY)
    } finally {
        if (gesture == ImageGesture.Dismiss && !committed) dismissal.restore()
    }
}

private fun recordDismissSample(
    gesture: ImageGesture?,
    event: PointerEvent,
    pointerId: androidx.compose.ui.input.pointer.PointerId,
    tracker: VelocityTracker,
) {
    if (gesture != ImageGesture.Dismiss) return
    event.changes.firstOrNull { it.id == pointerId }?.let { tracker.addPosition(it.uptimeMillis, it.position) }
}

private fun shouldCommitDismiss(
    gesture: ImageGesture?,
    dragY: Float,
    velocityY: Float,
    thresholds: DismissThresholds,
): Boolean =
    gesture == ImageGesture.Dismiss &&
        (
            dragY >= thresholds.distancePx ||
                (dragY >= thresholds.flingMinDistancePx && velocityY >= thresholds.flingVelocityPx)
        )

private fun PointerEvent.applyImageGesture(
    gesture: ImageGesture?,
    pan: Offset,
    zoom: ImageZoom,
    dismissal: ViewerDismissal,
    totalY: Float,
) {
    when (gesture) {
        ImageGesture.Transform -> {
            val centroid = calculateCentroid(useCurrent = false)
            if (centroid != Offset.Unspecified) zoom.transform(calculateZoom(), centroid, pan)
        }
        ImageGesture.Dismiss -> dismissal.drag(pan, totalY)
        ImageGesture.Pager, null -> return
    }
    changes.forEach { it.consume() }
}

private fun classifyGesture(
    event: PointerEvent,
    total: Offset,
    zoom: Float,
    touchSlop: Float,
    dragToDismiss: Boolean,
): ImageGesture? =
    when {
        event.changes.count { it.pressed } > 1 -> ImageGesture.Transform
        total.getDistance() < touchSlop -> null
        zoom > MINIMUM_ZOOM -> ImageGesture.Transform
        abs(total.x) >= abs(total.y) -> ImageGesture.Pager
        total.y > 0 && dragToDismiss -> ImageGesture.Dismiss
        else -> ImageGesture.Pager
    }

private class LiveHoldPress {
    var token: Long? = null
}

@Stable
private class ViewerLivePhoto(
    private val playback: OverlayPlayback,
    private val refreshSource: (String) -> (suspend () -> String?)?,
) : Player.Listener {
    val manager: SingleExoPlayerManager get() = playback.manager
    val player: Player get() = playback.player
    var playing by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var aspect by mutableStateOf<Float?>(null)
        private set
    private var generation = 0L
    private var activeUrl: String? = null
    private var forbiddenUrls by mutableStateOf(emptySet<String>())

    fun isForbidden(url: String): Boolean = url in forbiddenUrls

    fun start(
        url: String,
        loop: Boolean = false,
    ): Long? {
        if (isForbidden(url)) return null
        val token = ++generation
        failed = false
        aspect = null
        activeUrl = url
        playing = true
        playback.play(url, loop = loop, refreshUrl = refreshSource(url))
        return token
    }

    fun stop() {
        generation++
        activeUrl = null
        playback.close()
        playing = false
        failed = false
    }

    fun endHold(token: Long) {
        if (generation == token) stop()
    }

    fun toggle(url: String) {
        if (playing) stop() else start(url)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED && playback.ownsPlayback) stop()
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (playback.ownsPlayback) {
            aspect = mediaAspect(videoSize.width * videoSize.pixelWidthHeightRatio, videoSize.height)
        }
    }

    fun reportFailure() {
        if (playback.ownsPlayback) {
            val error = player.playerError ?: return
            if (BuildConfig.DEBUG) android.util.Log.d("WeiboLive", livePlaybackDiagnostic(error))
            val forbidden = error.isMediaPlaybackDenied()
            if (forbidden) activeUrl?.let { forbiddenUrls = forbiddenUrls + it }
            stop()
            failed = !forbidden
        }
    }
}
