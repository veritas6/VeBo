package com.weiboreopen.app.ui.discover

import androidx.compose.runtime.Immutable
import com.weiboreopen.app.design.formatTactileCount
import com.weiboreopen.core.UserProfile
import com.weiboreopen.core.Status as StatusSummary

@Immutable
data class HotTopicRow(
    val rank: Int,
    val word: String,
    val heatText: String? = null,
    val badgeText: String? = null,
) {
    companion object {
        fun fromHeat(
            rank: Int,
            word: String,
            heat: Long?,
            badgeText: String? = null,
        ): HotTopicRow = HotTopicRow(rank, word, heat?.takeIf { it >= 0 }?.let(::formatTactileCount), badgeText)
    }
}

@Immutable
enum class DiscoverBrowseTab(
    val label: String,
) {
    HotTopics("热搜榜"),
    HotFeed("热门动态"),
}

@Immutable
enum class SearchResultTab(
    val label: String,
) {
    Posts("动态"),
    Users("用户"),
}

/** Lists are immutable snapshots supplied by the screen owner. */
@Suppress("LongParameterList") // Independent tabs extend the existing public state contract.
@Immutable
data class DiscoverUiState(
    val query: String = "",
    val recentSearches: List<String> = emptyList(),
    val hotTopics: List<HotTopicRow> = emptyList(),
    val hotLoading: Boolean = false,
    val hotError: String? = null,
    val searchResults: List<StatusSummary> = emptyList(),
    val searching: Boolean = false,
    val searchError: String? = null,
    val searchNeedsVerification: Boolean = false,
    val submittedQuery: String? = null,
    val browseTab: DiscoverBrowseTab = DiscoverBrowseTab.HotTopics,
    val hotFeed: List<StatusSummary> = emptyList(),
    val hotFeedAttempted: Boolean = false,
    val hotFeedLoading: Boolean = false,
    val hotFeedError: String? = null,
    val searchTab: SearchResultTab = SearchResultTab.Posts,
    val userResults: List<UserProfile> = emptyList(),
    val usersSearching: Boolean = false,
    val usersError: String? = null,
    val hideSearchHotTopics: Boolean = false,
) {
    val isBrowsing: Boolean get() = query.isBlank()
    val visibleUsers: List<UserProfile> get() = if (visibleSearchQuery != null) userResults else emptyList()

    /** Visible results must belong to the text currently in the field. */
    val visibleSearchQuery: String? get() = submittedQuery?.takeIf { it.isNotBlank() && it == query.trim() }

    /** Use for each submitted search before publishing results for that query. */
    fun beginSearch(input: String): DiscoverUiState {
        val term = input.trim()
        if (term.isEmpty()) return this

        return copy(
            query = term,
            recentSearches = recentSearchHistory(term, recentSearches),
            searchResults = emptyList(),
            searching = searchTab == SearchResultTab.Posts,
            searchError = null,
            searchNeedsVerification = false,
            submittedQuery = term,
            userResults = emptyList(),
            usersSearching = searchTab == SearchResultTab.Users,
            usersError = null,
        )
    }
}

sealed interface DiscoverAction {
    data class ChangeQuery(
        val query: String,
    ) : DiscoverAction

    data class SubmitSearch(
        val query: String,
    ) : DiscoverAction

    data object ClearRecent : DiscoverAction

    data object RefreshHot : DiscoverAction

    data class DeleteRecent(
        val query: String,
    ) : DiscoverAction

    data class SelectBrowseTab(
        val tab: DiscoverBrowseTab,
    ) : DiscoverAction

    data object RefreshHotFeed : DiscoverAction

    data class SelectSearchTab(
        val tab: SearchResultTab,
    ) : DiscoverAction

    data class OpenUser(
        val uid: String,
    ) : DiscoverAction

    data class ToggleFollowUser(
        val uid: String,
        val follow: Boolean,
    ) : DiscoverAction
}

private const val RECENT_SEARCH_LIMIT = 10

private fun recentSearchHistory(
    term: String,
    previous: List<String>,
): List<String> =
    (sequenceOf(term) + previous.asSequence())
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinctBy(String::lowercase)
        .take(RECENT_SEARCH_LIMIT)
        .toList()
