package com.weiboreopen.app.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import coil3.BitmapImage
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Scale
import com.weiboreopen.app.BuildConfig
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.ScreenTransition
import com.weiboreopen.app.design.SyncDialogSystemBars
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.design.rememberScreenTransition
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.SingleExoPlayerManager
import com.weiboreopen.core.isMediaPlaybackDenied
import com.weiboreopen.core.isMediaVerificationRequired
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private const val DOUBLE_TAP_ZOOM = 2.5f
private const val MAX_IMAGE_DECODE_EDGE = 3072
private const val DISMISS_DRAG_DISTANCE_FRACTION = 0.42f
private const val DISMISS_HORIZONTAL_DAMPING = 0.85f
private const val DISMISS_SCALE_DROP = 0.34f
private const val DISMISS_BACKDROP_FADE = 0.88f
private const val DISMISS_CONTROLS_FADE_RATE = 4.5f
private const val DISMISS_MAX_CORNER_DP = 20f
private const val DISMISS_CORNER_EPSILON = 0.5f
private const val MAX_EXIT_VELOCITY = 5f
private const val LIVE_UNAVAILABLE_DISMISS_MS = 2_500L
private const val LIVE_UNAVAILABLE_TEXT_ALPHA = 0.85f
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
    val transition =
        rememberScreenTransition {
            live.stop()
            actions.onClose()
        }
    var closingDuringScroll by remember { mutableStateOf(false) }
    val close = {
        if (pager.isScrollInProgress) closingDuringScroll = true
        transition.close()
    }

    val current = pictures[pager.currentPage.coerceIn(pictures.indices)]
    val reduced = rememberReducedMotion()
    val dismissal = rememberViewerDismissal(reduced)
    val flight = rememberViewerFlight(transition, pager, current.url, reduced || closingDuringScroll, dismissal)
    val options =
        ViewerOptions(tapToDismiss, dragToDismiss, reduced, flight, pager, close) {
            dismissal.commitDismiss(flight.window.height, it, transition)
        }
    LivePhotoLifecycle(live, pager, pictures)

    Box(
        modifier =
            transition
                .transform(modifier.fillMaxSize()) { flight.tile != null }
                .onSizeChanged(flight.window::resize)
                .drawBehind {
                    drawRect(Color.Black.copy(alpha = flight.progress * dismissal.backdropAlpha(size.height)))
                },
    ) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { index ->
            ImageViewerPage(
                picture = pictures[index],
                page = index,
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
                        .graphicsLayer { alpha = flight.chrome * dismissal.controlsAlpha(size.height) }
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
    dismissal: ViewerDismissal,
): ImageFlight {
    val revealSource by remember(dismissal) { derivedStateOf { dismissal.translationY != 0f || dismissal.dismissing } }
    // Predictive back can start without a click. Keep its fallback even if the pager settles mid-exit.
    val fullyVisible by remember(transition) { derivedStateOf { transition.visibility == 1f } }
    val scrolling = pager.isScrollInProgress
    val startedDuringScroll = remember(fullyVisible) { !fullyVisible && scrolling }
    val sharedCloseActive = !disableShared && !scrolling && !startedDuringScroll
    return rememberImageFlight(transition, pager.currentPage, url, !sharedCloseActive, revealSource)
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
                val denial = live.denialFor(url)
                if (denial != null) {
                    LivePhotoDenial(
                        url = url,
                        denial = denial,
                        dismissed = url in live.dismissedDenials,
                        onDismiss = { live.dismissDenial(url) },
                        onOfficialLogin = actions.onOfficialLogin,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                } else {
                    LivePhotoAction(live, url, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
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
    Box(modifier) {
        SocialIconButton(
            glyph = SocialGlyph.More,
            onClick = { open = true },
            modifier = Modifier.size(48.dp).clip(CircleShape).background(MediaControlsBackground),
            label = "更多图片选项",
            tint = Color.White,
        )
        if (open) {
            MediaOptionsSheet(onDismiss = { open = false }) {
                MediaOption(SocialGlyph.Download, "下载图片") {
                    open = false
                    actions.onSaveOriginal(picture)
                }
                onSaveAll?.let { saveAll ->
                    MediaOption(SocialGlyph.Photo, "下载全部 $pageCount 张") {
                        open = false
                        saveAll()
                    }
                }
                MediaOption(SocialGlyph.Share, "系统分享") {
                    open = false
                    actions.onShare(picture)
                }
            }
        }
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
    url: String,
    denial: LiveDenial,
    dismissed: Boolean,
    onDismiss: () -> Unit,
    onOfficialLogin: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val fade = if (rememberReducedMotion()) snap<Float>() else Motion.FadeFast
    LaunchedEffect(url, denial, dismissed) {
        if (denial == LiveDenial.Unavailable && !dismissed) {
            delay(LIVE_UNAVAILABLE_DISMISS_MS)
            onDismiss()
        }
    }
    AnimatedVisibility(
        visible = denial == LiveDenial.VerificationRequired || !dismissed,
        modifier = modifier,
        enter = fadeIn(fade),
        exit = fadeOut(fade),
    ) {
        when (denial) {
            LiveDenial.Unavailable -> LiveStatusPill("动态图暂不可播")
            LiveDenial.VerificationRequired ->
                if (onOfficialLogin != null) {
                    MediaAction("动态图需验证 · 前往验证", onOfficialLogin)
                } else {
                    LiveStatusPill("动态图需验证")
                }
        }
    }
}

@Composable
private fun LiveStatusPill(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier =
            modifier
                .background(MediaControlsBackground, CircleShape)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        color = Color.White.copy(alpha = LIVE_UNAVAILABLE_TEXT_ALPHA),
        style = MaterialTheme.typography.labelMedium,
    )
}

private data class ViewerOptions(
    val tapToDismiss: Boolean,
    val dragToDismiss: Boolean,
    val reducedMotion: Boolean,
    val flight: ImageFlight,
    val pager: PagerState,
    val close: () -> Unit,
    val commitDragClose: (Float) -> Unit,
)

internal data class DismissThresholds(
    val distancePx: Float,
    val flingMinDistancePx: Float,
    val flingVelocityPx: Float,
) {
    fun shouldDismiss(
        dragY: Float,
        velocityY: Float,
    ): Boolean {
        val outwardVelocity = if (dragY < 0f) -velocityY else velocityY
        return outwardVelocity > -flingVelocityPx &&
            (abs(dragY) >= distancePx || (outwardVelocity >= flingVelocityPx && abs(dragY) >= flingMinDistancePx))
    }
}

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
internal fun rememberPageZoom(
    url: String,
    pager: PagerState,
    page: Int,
    reduced: Boolean,
): ImageZoom {
    val scope = rememberCoroutineScope()
    val latestReduced by rememberUpdatedState(reduced)
    val zoom = remember(url, scope) { ImageZoom(scope) { latestReduced } }
    // Playback pauses as soon as the pager moves. Reading position survives until a different page settles.
    val settled = pager.settledPage == page
    LaunchedEffect(zoom, settled) { if (!settled) zoom.reset() }
    return zoom
}

@Composable
private fun ImageViewerPage(
    picture: PostMedia.Picture,
    page: Int,
    live: ViewerLivePhoto?,
    dismissal: ViewerDismissal,
    options: ViewerOptions,
    modifier: Modifier = Modifier,
) {
    val thresholds = rememberDismissThresholds()
    val latestClose by rememberUpdatedState(options.close)
    val latestCommit by rememberUpdatedState(options.commitDragClose)
    val zoom = rememberPageZoom(picture.url, options.pager, page, options.reducedMotion)
    val active = live != null
    val flight = options.flight.takeIf { active }
    val previewAspect = flight?.tile?.aspect
    SideEffect { if (previewAspect != null) zoom.previewAspect = previewAspect }

    Box(
        modifier =
            modifier
                .graphicsLayer {
                    val frame = flight?.frame(size, zoom, dismissal.dragFrame(size.height))
                    clip = frame != null || zoom.scale > MINIMUM_ZOOM
                    shape = frame ?: RectangleShape
                }.onSizeChanged {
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
        val drag = dismissal.dragFrame(viewportHeight)
        val frame = flight?.frame(size, zoom, drag)
        val p = flight?.progress ?: 1f
        val offset = zoom.boundedOffset
        scaleX = frame?.scale ?: (zoom.scale * zoom.widthScale * drag.scale)
        scaleY = scaleX
        translationX = (frame?.translation?.x ?: drag.offset.x) + offset.x * p * drag.scale
        translationY = (frame?.translation?.y ?: drag.offset.y) + offset.y * p * drag.scale
        clip = frame == null && drag.cornerDp > DISMISS_CORNER_EPSILON
        if (clip) shape = RoundedCornerShape(drag.cornerDp.dp)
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
    val source = picture.preferredUrl(small = !LocalReaderStyle.current.mediaReading.pictures.viewOriginal)
    var failed by remember(source) { mutableStateOf(false) }
    var regionKey by remember(source, viewport) { mutableStateOf<String?>(null) }
    val request =
        remember(context, source, viewport) {
            ImageRequest
                .Builder(context)
                .data(source)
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
                val needsDetail = zoom.widthScale > 1f && image.width < viewport.width * DOUBLE_TAP_ZOOM
                regionKey =
                    if (image is BitmapImage && needsDetail) {
                        state.result.diskCacheKey ?: source
                    } else {
                        null
                    }
            },
        )
        regionKey?.let { TallPicture(it, zoom) }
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
    private var translation by mutableStateOf(Offset.Zero)
    private var rollback: Job? = null
    private var originY = 0f
    val translationY get() = translation.y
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
        return (abs(translationY) / span).coerceIn(0f, 1f)
    }

    fun backdropAlpha(viewportHeight: Float): Float = 1f - progress(viewportHeight) * DISMISS_BACKDROP_FADE

    fun controlsAlpha(viewportHeight: Float): Float =
        (1f - progress(viewportHeight) * DISMISS_CONTROLS_FADE_RATE).coerceIn(0f, 1f)

    fun contentScale(viewportHeight: Float): Float = 1f - progress(viewportHeight) * DISMISS_SCALE_DROP

    fun contentCornerDp(viewportHeight: Float): Float = progress(viewportHeight) * DISMISS_MAX_CORNER_DP

    fun dragFrame(height: Float) = ImageDrag(translation, contentScale(height), contentCornerDp(height))

    fun drag(
        pan: Offset,
        totalY: Float,
    ) {
        if (dismissing) return
        if (rollback != null) {
            rollback?.cancel()
            rollback = null
            originY = translationY
        }
        translation = Offset(if (reduced) 0f else translation.x + pan.x * DISMISS_HORIZONTAL_DAMPING, originY + totalY)
    }

    fun restore() {
        if (dismissing) return
        rollback?.cancel()
        originY = 0f
        val start = translation
        if (reduced) {
            translation = Offset.Zero
        } else {
            rollback =
                scope.launch {
                    Animatable(1f).animateTo(0f, Motion.Expressive.spec()) { translation = start * value }
                }
        }
    }

    // Return from the release position through the same thumbnail flight as tap and system back.
    fun commitDismiss(
        viewportHeight: Float,
        velocityY: Float,
        transition: ScreenTransition,
    ) {
        if (dismissing) return
        dismissing = true
        val speed = if (translationY * velocityY > 0f) abs(velocityY) / viewportHeight else 0f
        transition.closeWithVelocity(speed.coerceAtMost(MAX_EXIT_VELOCITY))
    }
}

@Stable
internal class ImageZoom(
    private val scope: CoroutineScope,
    private val reduced: () -> Boolean,
) {
    private var animation: Job? = null
    private var fling: Job? = null
    private var readingY: Float? = null
    private var zoomingIn = false
    private var anchored by mutableStateOf(false)
    var previewAspect by mutableFloatStateOf(1f)
    private var decodedAspect by mutableStateOf<Float?>(null)
    var aspect: Float
        get() = decodedAspect ?: previewAspect
        set(value) {
            decodedAspect = value
        }
    var viewport by mutableStateOf(MediaSize(0f, 0f))
    var scale by mutableFloatStateOf(MINIMUM_ZOOM)
        private set
    private var offset by mutableStateOf<MediaOffset?>(null)

    // Keep the decoded image inside a viewport-sized layer. Only the GPU transform grows for a tall image.
    val widthScale get() = if (viewport.height > 0f) maxOf(1f, viewport.width / (viewport.height * aspect)) else 1f
    private val pictureSize get() = MediaSize(viewport.width, viewport.width / aspect)
    private val travel get() = ((pictureSize.height - viewport.height) / 2f).coerceAtLeast(0f)

    val boundedOffset: MediaOffset
        get() {
            val picture = pictureSize
            val bounds = if (anchored && picture.height < viewport.height) picture else viewport
            return clampPan(offset ?: MediaOffset(0f, travel), scale, picture, bounds)
        }

    fun canScroll(dy: Float): Boolean = if (dy > 0f) boundedOffset.y < travel else boundedOffset.y > -travel

    fun stopScroll() {
        fling?.cancel()
    }

    fun flingScroll(speed: Float) {
        if (reduced() || !canScroll(speed)) return
        stopScroll()
        fling =
            scope.launch {
                Animatable(boundedOffset.y).apply {
                    updateBounds(-travel, travel)
                    animateDecay(speed, exponentialDecay()) { offset = MediaOffset(0f, value) }
                }
            }
    }

    fun toggle(anchor: Offset) {
        zoomingIn = if (animation?.isActive == true) !zoomingIn else scale == MINIMUM_ZOOM
        animation?.cancel()
        val start = scale
        val from = boundedOffset
        val target = if (zoomingIn) DOUBLE_TAP_ZOOM else MINIMUM_ZOOM
        if (zoomingIn) anchored = true
        if (start == MINIMUM_ZOOM) readingY = from.y
        val to = if (zoomingIn) anchoredOffset(target, anchor, Offset.Zero) else MediaOffset(0f, readingY ?: travel)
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
        if (scale == MINIMUM_ZOOM && factor > 1f) readingY = boundedOffset.y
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
        stopScroll()
        readingY = null
        offset = null
        scale = MINIMUM_ZOOM
        anchored = false
    }
}

private enum class ImageGesture { Pager, Transform, Scroll, Dismiss, Ignore }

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
    zoom.stopScroll()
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
            if (event.changes.any { it.isConsumed }) return
            gesture = event.handlePinch(gesture, dismissal)
            gesture = gesture ?: classifyGesture(total, zoom, touchSlop, config.dragToDismiss)
            recordDragSample(gesture, event, down.id, velocityTracker)
            event.applyImageGesture(gesture, pan, zoom, dismissal, total.y)
        } while (event.changes.any { it.pressed })
        val velocityY = velocityTracker.calculateVelocity().y
        if (gesture == ImageGesture.Scroll) zoom.flingScroll(velocityY)
        committed =
            gesture == ImageGesture.Dismiss &&
            !zoom.canScroll(dismissal.translationY) &&
            config.thresholds.shouldDismiss(dismissal.translationY, velocityY)
        if (committed) config.onCommitClose(velocityY)
    } finally {
        if (gesture == ImageGesture.Dismiss && !committed) dismissal.restore()
    }
}

private fun PointerEvent.handlePinch(
    gesture: ImageGesture?,
    dismissal: ViewerDismissal,
): ImageGesture? {
    if (gesture == ImageGesture.Pager || changes.count { it.pressed } < 2) return gesture
    if (gesture == ImageGesture.Dismiss) dismissal.restore()
    return ImageGesture.Transform
}

private fun recordDragSample(
    gesture: ImageGesture?,
    event: PointerEvent,
    pointerId: androidx.compose.ui.input.pointer.PointerId,
    tracker: VelocityTracker,
) {
    if (gesture != ImageGesture.Dismiss && gesture != ImageGesture.Scroll) return
    event.changes.firstOrNull { it.id == pointerId }?.let { tracker.addPosition(it.uptimeMillis, it.position) }
}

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
        ImageGesture.Scroll -> zoom.transform(1f, Offset.Zero, pan)
        ImageGesture.Dismiss -> dismissal.drag(pan, totalY)
        ImageGesture.Ignore -> Unit
        ImageGesture.Pager, null -> return
    }
    changes.forEach { it.consume() }
}

private fun classifyGesture(
    total: Offset,
    zoom: ImageZoom,
    touchSlop: Float,
    dragToDismiss: Boolean,
): ImageGesture? =
    when {
        total.getDistance() < touchSlop -> null
        zoom.scale > MINIMUM_ZOOM -> ImageGesture.Transform
        abs(total.x) >= abs(total.y) -> ImageGesture.Pager
        zoom.canScroll(total.y) -> ImageGesture.Scroll
        dragToDismiss -> ImageGesture.Dismiss
        else -> ImageGesture.Ignore
    }

private class LiveHoldPress {
    var token: Long? = null
}

private enum class LiveDenial {
    Unavailable,
    VerificationRequired,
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
    private var deniedUrls by mutableStateOf<Map<String, LiveDenial>>(emptyMap())
    var dismissedDenials by mutableStateOf(emptySet<String>())
        private set

    fun denialFor(url: String): LiveDenial? = deniedUrls[url]

    fun dismissDenial(url: String) {
        dismissedDenials = dismissedDenials + url
    }

    fun start(
        url: String,
        loop: Boolean = false,
    ): Long? {
        if (url in deniedUrls) return null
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
            if (forbidden) {
                val denial =
                    if (error.isMediaVerificationRequired()) {
                        LiveDenial.VerificationRequired
                    } else {
                        LiveDenial.Unavailable
                    }
                activeUrl?.let { deniedUrls = deniedUrls + (it to denial) }
            }
            stop()
            failed = !forbidden
        }
    }
}
