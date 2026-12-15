package com.weiboreopen.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.weiboreopen.core.FeedGroup

internal class FeedGroupSelection {
    var id by mutableStateOf<String?>(null)
        private set

    private var refreshPending = false

    fun select(
        destination: String?,
        autoRefresh: Boolean,
    ) {
        if (id == destination) return
        id = destination
        refreshPending = autoRefresh
    }

    fun retainAvailable(groups: List<FeedGroup>) {
        if (id != null && groups.none { it.id == id }) {
            id = null
            refreshPending = false
        }
    }

    fun consumeRefresh(groupId: String?): Boolean {
        if (!refreshPending || groupId != id) return false
        refreshPending = false
        return true
    }
}
