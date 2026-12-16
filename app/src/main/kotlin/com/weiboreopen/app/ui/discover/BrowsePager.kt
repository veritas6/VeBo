package com.weiboreopen.app.ui.discover

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.LocalHomePageActive
import com.weiboreopen.app.LocalHomePager
import com.weiboreopen.app.TabDrag
import com.weiboreopen.app.awaitHorizontalStart
import com.weiboreopen.app.commitTabSwipe
import com.weiboreopen.app.design.LocalTabPosition
import com.weiboreopen.app.design.MagneticSegmentedControl
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.trackHorizontalDrag
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.sign

@Composable
internal fun BrowsePager(
    state: DiscoverUiState,
    lists: DiscoverLists,
    onAction: (DiscoverAction) -> Unit,
    recent: @Composable () -> Unit,
    content: @Composable (DiscoverBrowseTab, LazyListState) -> Unit,
) {
    if (state.hideSearchHotTopics) {
        content(state.browseTab, lists.browse)
        return
    }
    val pages = DiscoverBrowseTab.entries
    DiscoverPages(
        pages.map { it.label },
        state.browseTab.ordinal,
        { onAction(DiscoverAction.SelectBrowseTab(pages[it])) },
        header = { tabs ->
            recent()
            Row(
                Modifier.padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs(Modifier.weight(1f))
                val topics = state.browseTab == DiscoverBrowseTab.HotTopics
                val refresh = if (topics) DiscoverAction.RefreshHot else DiscoverAction.RefreshHotFeed
                SocialIconButton(
                    SocialGlyph.Refresh,
                    onClick = { onAction(refresh) },
                    label = "刷新${state.browseTab.label}",
                    enabled = if (topics) !state.hotLoading else !state.hotFeedLoading,
                )
            }
        },
    ) { index ->
        val tab = pages[index]
        val position =
            lists.browsePositions?.get(tab)
                ?: if (tab == state.browseTab) lists.browse else remember { LazyListState() }
        content(tab, position)
    }
}

@Composable
internal fun DiscoverPages(
    labels: List<String>,
    selected: Int,
    select: (Int) -> Unit,
    modifier: Modifier = Modifier,
    header: @Composable (@Composable (Modifier) -> Unit) -> Unit = { tabs ->
        tabs(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    },
    content: @Composable (Int) -> Unit,
) {
    SegmentedPages(labels, selected, select, layout = { input, tabs, body ->
        CollapsingPages(header = { header(tabs) }, modifier = modifier.then(input), body = body)
    }, content = content)
}

@Composable
internal fun SegmentedPages(
    labels: List<String>,
    selected: Int,
    select: (Int) -> Unit,
    layout: @Composable (Modifier, @Composable (Modifier) -> Unit, @Composable () -> Unit) -> Unit,
    content: @Composable (Int) -> Unit,
) {
    val pager = rememberPagerState(initialPage = selected) { labels.size }
    val scope = rememberCoroutineScope()
    val reduced = rememberReducedMotion()
    val active = LocalHomePageActive.current
    val latestSelect by rememberUpdatedState(select)
    val latestSelected by rememberUpdatedState(selected)
    val motion =
        remember(pager, scope) {
            BrowseMotion(pager, scope) { if (it != latestSelected) latestSelect(it) }
        }
    val home = LocalHomePager.current
    LaunchedEffect(motion, selected) { motion.align(selected) }
    DisposableEffect(home, motion, reduced) {
        val start: (Float) -> TabDrag? = { motion.start(it, reduced) }
        home?.browseDrag = start
        onDispose { if (home?.browseDrag === start) home.browseDrag = null }
    }
    val input = if (active && home == null) Modifier.browseSwipe(motion, reduced) else Modifier
    layout(input, { tabModifier ->
        CompositionLocalProvider(LocalTabPosition provides { motion.position }) {
            MagneticSegmentedControl(labels, pager.currentPage, motion::choose, tabModifier)
        }
    }) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            userScrollEnabled = false,
            beyondViewportPageCount = 1,
        ) { index ->
            Box(if (index == selected) Modifier else Modifier.clearAndSetSemantics { }) { content(index) }
        }
    }
}

@Composable
private fun CollapsingPages(
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    body: @Composable () -> Unit,
) {
    val scroll = remember { CollapsingHeader() }
    Layout(
        modifier = modifier.fillMaxSize().clipToBounds().nestedScroll(scroll),
        content = {
            Column(Modifier.verticalScroll(rememberScrollState())) { header() }
            body()
        },
    ) { children, constraints ->
        val top = children.first().measure(constraints.copy(minHeight = 0, maxHeight = constraints.maxHeight * 3 / 4))
        scroll.height = top.height
        val visible = top.height - scroll.hidden.roundToInt().coerceIn(0, top.height)
        val height = constraints.maxHeight - visible
        val page = children.last().measure(constraints.copy(minHeight = height, maxHeight = height))
        layout(constraints.maxWidth, constraints.maxHeight) {
            top.placeRelative(0, visible - top.height)
            page.placeRelative(0, visible)
        }
    }
}

private class CollapsingHeader : NestedScrollConnection {
    var height = 0
    var hidden by mutableFloatStateOf(0f)
        private set

    override fun onPreScroll(
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        val before = hidden.coerceAtMost(height.toFloat())
        hidden = (before - available.y).coerceIn(0f, height.toFloat())
        return Offset(0f, before - hidden)
    }
}

private suspend fun PagerState.followBrowseDrag(offsets: Channel<Float>) {
    scroll(MutatePriority.UserInput) {
        for (position in offsets) {
            scrollBy((position - currentPage - currentPageOffsetFraction) * layoutInfo.pageSize)
        }
    }
}

// The business selection follows settlement. A second gesture must already know where
// the first one was heading, and resume from the pixels currently on screen.
private class BrowseMotion(
    private val pager: PagerState,
    private val scope: CoroutineScope,
    private val select: (Int) -> Unit,
) {
    val position get() = pager.currentPage + pager.currentPageOffsetFraction
    private var target = pager.currentPage
    private var motion: Job? = null

    fun start(
        direction: Float,
        reduced: Boolean,
    ): TabDrag? {
        val neighbour = target - direction.toInt()
        if (neighbour !in 0 until pager.pageCount) return null
        return BrowseDrag(this, direction, neighbour, reduced)
    }

    suspend fun align(selected: Int) {
        if (selected != target || motion == null) {
            motion?.cancel()
            target = selected
            pager.scrollToPage(selected)
        }
    }

    fun choose(page: Int) {
        motion?.cancel()
        target = page
        motion =
            scope.launch {
                pager.scrollToPage(page)
                select(page)
            }
    }

    fun drag(
        offsets: Channel<Float>,
        reduced: Boolean,
    ) {
        motion?.cancel()
        motion =
            scope.launch {
                pager.followBrowseDrag(offsets)
                if (reduced) {
                    pager.scrollToPage(target)
                } else {
                    pager.animateScrollToPage(target, animationSpec = Motion.Snappy.spec())
                }
                if (pager.settledPage == target) select(target)
            }
    }

    fun release(page: Int) {
        target = page
    }
}

private class BrowseDrag(
    private val motion: BrowseMotion,
    private val direction: Float,
    private val neighbour: Int,
    reduced: Boolean,
) : TabDrag {
    private val origin = motion.position
    private val offsets = Channel<Float>(Channel.CONFLATED)
    private var distance = 0f

    init {
        motion.drag(offsets, reduced)
    }

    override fun move(dx: Float) {
        distance = (dx * direction).coerceIn(0f, 1f)
        offsets.trySend(origin - direction * distance)
    }

    override fun finish(velocity: Float?) {
        if (velocity != null && commitTabSwipe(distance, velocity * direction)) motion.release(neighbour)
        offsets.close()
    }
}

// Independent search leaves both outer edges to the enclosing swipe-back controller.
// In the home pager the parent routes each gesture, even while Discover is moving into view.
private fun Modifier.browseSwipe(
    motion: BrowseMotion,
    reduced: Boolean,
): Modifier =
    pointerInput(motion, reduced) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val start = awaitHorizontalStart(down) ?: return@awaitEachGesture
            val drag = motion.start((start.position.x - down.position.x).sign, reduced) ?: return@awaitEachGesture
            trackHorizontalDrag(down, start, drag::move, drag::finish)
        }
    }
