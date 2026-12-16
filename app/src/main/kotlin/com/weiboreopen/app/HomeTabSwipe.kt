package com.weiboreopen.app

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.animate
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.SwipeBackMath
import com.weiboreopen.app.design.WeiboHapticType
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.design.rememberWeiboHaptics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

private const val SWITCH_DISTANCE = 0.25f
private const val MIN_FLING_DISTANCE = 0.06f
private const val FLING_DP_PER_SECOND = 750f
private const val LONG_PULL = 0.75f
internal val LocalHomePageActive = compositionLocalOf { true }

internal fun adjacentTab(
    tabs: List<HomeTab>,
    current: HomeTab,
    dx: Float,
): HomeTab? {
    val index = tabs.indexOf(current)
    if (index < 0 || dx == 0f) return null
    return tabs.getOrNull(index - dx.sign.toInt())
}

internal fun commitTabSwipe(
    distanceFraction: Float,
    forwardDpPerSecond: Float,
): Boolean {
    if (forwardDpPerSecond <= -FLING_DP_PER_SECOND) return false
    val fling = distanceFraction >= MIN_FLING_DISTANCE && forwardDpPerSecond >= FLING_DP_PER_SECOND
    return distanceFraction >= SWITCH_DISTANCE || fling
}

@Composable
internal fun rememberHomePager(
    tab: HomeTab,
    hideHotTab: Boolean,
    drawer: HomeDrawerMotion,
    onNavigate: (HomeTab) -> Unit,
): HomePagerState {
    val tabs = remember(hideHotTab) { visiblePrimaryTabs(hideHotTab) }
    val index = tabs.indexOf(tab).coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = index) { tabs.size }
    val scope = rememberCoroutineScope()
    val reduced = rememberReducedMotion()
    val navigate by rememberUpdatedState(onNavigate)
    val state =
        remember(pager, tabs, index, drawer, reduced) {
            HomePagerState(pager, tabs, index, drawer, scope, reduced) { navigate(it) }
        }
    DisposableEffect(state) { onDispose { state.cancel() } }
    return state
}

internal class HomePagerState(
    val pager: PagerState,
    val tabs: List<HomeTab>,
    val index: Int,
    val drawer: HomeDrawerMotion,
    private val scope: CoroutineScope,
    private val reduced: Boolean,
    private val navigate: (HomeTab) -> Unit,
) {
    val position get() = pager.currentPage + pager.currentPageOffsetFraction
    private var motion: Job? = null

    fun cancel() {
        motion?.cancel()
    }

    fun select(tab: HomeTab) {
        cancel()
        motion = scope.launch { settle(tab) }
    }

    // Conflate absolute positions so delayed frames never lose distance. Keep one native scroll
    // mutation alive until release, including when a drag passes the pager's halfway point.
    fun drag(
        offsets: Channel<Float>,
        destination: () -> HomeTab?,
        onSnap: () -> Unit,
    ) {
        cancel()
        motion =
            scope.launch {
                pager.scroll(MutatePriority.UserInput) {
                    for (offset in offsets) {
                        scrollBy((index + offset - position) * pager.layoutInfo.pageSize)
                    }
                }
                val target = destination()
                settle(target)
                if (target != null) onSnap()
            }
    }

    private suspend fun settle(target: HomeTab?) {
        val page = target?.let(tabs::indexOf) ?: index
        if (reduced) {
            pager.scrollToPage(page)
        } else {
            pager.animateScrollToPage(page, animationSpec = Motion.Snappy.spec())
        }
        if (target != null && pager.settledPage == page) navigate(target)
    }
}

@Composable
internal fun HomeTabPager(
    state: HomePagerState,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    exposed: Boolean = true,
    content: @Composable (HomeTab) -> Unit,
) {
    val haptics = rememberWeiboHaptics()
    LaunchedEffect(state, enabled) {
        state.cancel()
        state.pager.scrollToPage(state.index)
    }
    val swipe =
        if (enabled) {
            Modifier.pointerInput(state, haptics) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val top = if (state.tabs[state.index] == HomeTab.Feed) 48.dp else 120.dp
                    if (down.position.y < top.toPx()) {
                        return@awaitEachGesture
                    }
                    val start = awaitHorizontalStart(down) ?: return@awaitEachGesture
                    val drag =
                        HomeDrag(state, (start.position.x - down.position.x).sign) {
                            haptics.perform(WeiboHapticType.SegmentSnap)
                        }
                    trackHorizontalDrag(down, start, drag::move, drag::finish)
                }
            }
        } else {
            Modifier
        }
    HorizontalPager(
        state = state.pager,
        modifier = modifier.fillMaxSize().then(swipe),
        beyondViewportPageCount = state.tabs.lastIndex,
        key = { state.tabs[it].name },
        userScrollEnabled = false,
    ) { page ->
        val selected = page == state.index
        val active = selected && exposed
        val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
        val inactiveOwner =
            remember(owner) {
                object : OnBackPressedDispatcherOwner by owner {
                    override val onBackPressedDispatcher = OnBackPressedDispatcher()
                }
            }
        CompositionLocalProvider(
            LocalHomePageActive provides active,
            LocalOnBackPressedDispatcherOwner provides if (active) owner else inactiveOwner,
        ) {
            Box(if (selected) Modifier else Modifier.clearAndSetSemantics { }) { content(state.tabs[page]) }
        }
    }
}

private class HomeDrag(
    private val state: HomePagerState,
    private val direction: Float,
    onSnap: () -> Unit,
) {
    private val origin = state.tabs[state.index]
    private val neighbor = adjacentTab(state.tabs, origin, direction)
    private val offsets = Channel<Float>(Channel.CONFLATED)
    private var target: HomeTab? = null
    private var distance = 0f

    init {
        state.drag(offsets, { target }, onSnap)
    }

    fun move(dx: Float) {
        distance = (dx * direction).coerceIn(0f, 1f)
        if (neighbor != null) offsets.trySend(-direction * distance)
        if (origin == HomeTab.Feed) {
            val progress = if (direction > 0f) distance else (distance - LONG_PULL) / (1f - LONG_PULL)
            state.drawer.drag(progress)
        }
    }

    fun finish(velocity: Float?) {
        val commit = velocity != null && commitTabSwipe(distance, direction * velocity)
        val drawer = origin == HomeTab.Feed && (direction > 0f || distance >= LONG_PULL)
        if (origin == HomeTab.Feed) state.drawer.settle(commit && drawer)
        if (commit && !drawer) target = neighbor
        offsets.close()
    }
}

internal suspend fun AwaitPointerEventScope.awaitHorizontalStart(down: PointerInputChange): PointerInputChange? {
    val slop = viewConfiguration.touchSlop
    // Main pass runs after descendants. A slider, long press or scrolling list can claim the stream first.
    var change = nextUnclaimed(down)
    while (change != null && change.pressed) {
        val delta = change.position - down.position
        if (SwipeBackMath.shouldCaptureHorizontalDrag(delta.x, delta.y, slop, allowLeftSwipe = true)) return change
        if (abs(delta.y) > slop) break
        change = nextUnclaimed(down)
    }
    return null
}

private suspend fun AwaitPointerEventScope.nextUnclaimed(down: PointerInputChange): PointerInputChange? =
    awaitPointerEvent().changes.singleOrNull()?.takeIf { it.id == down.id && !it.isConsumed }

internal suspend fun AwaitPointerEventScope.trackHorizontalDrag(
    down: PointerInputChange,
    start: PointerInputChange,
    move: (Float) -> Unit,
    finish: (Float?) -> Unit,
) {
    val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
    val width = size.width.coerceAtLeast(1)
    var change: PointerInputChange? = start
    var velocity: Float? = null
    try {
        while (change != null) {
            tracker.addPosition(change.uptimeMillis, change.position)
            change.consume()
            move((change.position.x - down.position.x) / width)
            if (!change.pressed) {
                velocity = tracker.calculateVelocity().x / density
                break
            }
            change = nextUnclaimed(down)
        }
    } finally {
        finish(velocity)
    }
}

@Composable
internal fun rememberHomeDrawerMotion(
    open: Boolean,
    onChange: (Boolean) -> Unit,
): HomeDrawerMotion {
    val scope = rememberCoroutineScope()
    val reduced = rememberReducedMotion()
    val change by rememberUpdatedState(onChange)
    val motion = remember(scope, reduced) { HomeDrawerMotion(scope, reduced) { change(it) } }
    LaunchedEffect(open, motion) { motion.animateTo(open) }
    return motion
}

internal class HomeDrawerMotion(
    private val scope: CoroutineScope,
    private val reduced: Boolean,
    private val onChange: (Boolean) -> Unit,
) {
    var progress by mutableFloatStateOf(0f)
        private set
    private var animation: Job? = null

    fun drag(fraction: Float) {
        animation?.cancel()
        progress = fraction.coerceIn(0f, 1f)
    }

    fun settle(open: Boolean) {
        onChange(open)
        animateTo(open)
    }

    fun animateTo(open: Boolean) {
        animation?.cancel()
        val target = if (open) 1f else 0f
        if (reduced || target == progress) {
            progress = target
        } else {
            animation =
                scope.launch {
                    animate(progress, target, animationSpec = Motion.Standard.spec()) { value, _ ->
                        progress = value.coerceIn(0f, 1f)
                    }
                }
        }
    }
}

internal fun Modifier.drawerDismissDrag(motion: HomeDrawerMotion): Modifier =
    pointerInput(motion) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val start = awaitHorizontalStart(down) ?: return@awaitEachGesture
            val from = motion.progress
            var travel = 0f
            trackHorizontalDrag(down, start, move = { delta ->
                travel = -delta
                motion.drag(from - travel)
            }) { velocity ->
                motion.settle(velocity == null || !commitTabSwipe(travel, -velocity))
            }
        }
    }
