package com.weiboreopen.app.ui.discover

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import com.weiboreopen.app.awaitHorizontalStart
import com.weiboreopen.app.commitTabSwipe
import com.weiboreopen.app.design.LocalTabPosition
import com.weiboreopen.app.design.MagneticSegmentedControl
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.trackHorizontalDrag
import kotlinx.coroutines.CoroutineScope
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
        recent = recent,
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
    recent: @Composable () -> Unit = {},
    content: @Composable (Int) -> Unit,
) {
    val pager = rememberPagerState(initialPage = selected) { labels.size }
    val scope = rememberCoroutineScope()
    val reduced = rememberReducedMotion()
    val active = LocalHomePageActive.current
    val latestSelect by rememberUpdatedState(select)
    LaunchedEffect(pager, selected, active) {
        if (pager.currentPage != selected || pager.currentPageOffsetFraction != 0f) pager.scrollToPage(selected)
    }
    val input =
        if (active) {
            Modifier.browseSwipe(pager, selected, scope, reduced) { latestSelect(it) }
        } else {
            Modifier
        }
    CollapsingPages(modifier = modifier.then(input), header = {
        recent()
        CompositionLocalProvider(LocalTabPosition provides { pager.currentPage + pager.currentPageOffsetFraction }) {
            MagneticSegmentedControl(labels, selected, select, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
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

/** Claim a drag only if a neighbour exists in this direction. The parent sees every unclaimed event. */
private fun Modifier.browseSwipe(
    pager: PagerState,
    selected: Int,
    scope: CoroutineScope,
    reduced: Boolean,
    select: (Int) -> Unit,
): Modifier =
    pointerInput(pager, selected, reduced) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val start = awaitHorizontalStart(down) ?: return@awaitEachGesture
            val direction = (start.position.x - down.position.x).sign
            val neighbour = selected - direction.toInt()
            if (neighbour !in 0 until pager.pageCount) return@awaitEachGesture
            val offsets = Channel<Float>(Channel.CONFLATED)
            var distance = 0f
            var destination = selected
            scope.launch {
                pager.followBrowseDrag(offsets)
                if (reduced) {
                    pager.scrollToPage(destination)
                } else {
                    pager.animateScrollToPage(destination, animationSpec = Motion.Snappy.spec())
                }
                if (destination != selected && pager.settledPage == destination) select(destination)
            }
            trackHorizontalDrag(down, start, move = { dx ->
                distance = (dx * direction).coerceIn(0f, 1f)
                offsets.trySend(selected - direction * distance)
            }) { velocity ->
                if (velocity != null && commitTabSwipe(distance, velocity * direction)) destination = neighbour
                offsets.close()
            }
        }
    }
