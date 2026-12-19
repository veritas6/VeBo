package com.weiboreopen.app.ui.discover

import androidx.compose.foundation.lazy.LazyListState
import com.weiboreopen.app.PreparedStatusCard

internal data class DiscoverLists(
    val browse: LazyListState,
    val posts: LazyListState,
    val users: LazyListState,
    val searchCards: List<PreparedStatusCard>,
    val hotCards: List<PreparedStatusCard>,
    val browsePositions: DiscoverBrowsePositions? = null,
)

/** Shared by the visible list and the owner's dock retap handler. */
internal class DiscoverBrowsePositions {
    private val positions = DiscoverBrowseTab.entries.associateWith { LazyListState() }

    operator fun get(tab: DiscoverBrowseTab): LazyListState = positions.getValue(tab)
}
