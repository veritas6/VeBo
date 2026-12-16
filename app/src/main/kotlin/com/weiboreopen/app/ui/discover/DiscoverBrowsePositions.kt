package com.weiboreopen.app.ui.discover

import androidx.compose.foundation.lazy.LazyListState

/** Shared by the visible list and the owner's dock retap handler. */
internal class DiscoverBrowsePositions {
    private val positions = DiscoverBrowseTab.entries.associateWith { LazyListState() }

    operator fun get(tab: DiscoverBrowseTab): LazyListState = positions.getValue(tab)
}
