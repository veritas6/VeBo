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
