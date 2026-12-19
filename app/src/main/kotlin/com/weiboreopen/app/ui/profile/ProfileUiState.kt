package com.weiboreopen.app.ui.profile

import androidx.compose.runtime.Immutable
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.UserGender
import com.weiboreopen.core.UserProfileDetail
import com.weiboreopen.core.Status as StatusSummary

@Immutable
data class UserProfileUi(
    val id: String,
    val name: String,
    val avatarUrl: String? = null,
    val bio: String = "",
    val verifiedReason: String? = null,
    val followersCount: Long? = null,
    val followingCount: Long = 0,
    val postsCount: Long = 0,
    val isSelf: Boolean = false,
    val isFollowing: Boolean? = null,
    val followsMe: Boolean? = null,
    val verified: Boolean = false,
    val verificationType: Int? = null,
    val coverUrl: String? = null,
    val location: String? = null,
    val gender: UserGender = UserGender.Unknown,
    val remark: String? = null,
    val isSpecialFollow: Boolean? = null,
    val isBlocked: Boolean? = null,
) {
    internal val relationshipLabel: String?
        get() =
            when {
                isSelf || followsMe != true -> null
                isFollowing == true -> "互相关注"
                isFollowing == false -> "关注了你"
                else -> null
            }
}

@Immutable
enum class ProfileTab(
    val label: String,
) {
    Posts("全部"),
    Favorites("收藏"),
    Media("相册"),
    Original("原创"),
    Videos("视频"),
    Liked("赞过"),
}

private val PublicProfileTabs = listOf(ProfileTab.Posts, ProfileTab.Original, ProfileTab.Media, ProfileTab.Videos)
private val SelfProfileTabs = PublicProfileTabs + listOf(ProfileTab.Liked, ProfileTab.Favorites)

/** [items] is an immutable snapshot. Each tab tracks its own pagination. */
@Immutable
data class ProfileTimelineUiState(
    val items: List<StatusSummary> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val hasMore: Boolean = false,
)

@Immutable
data class ProfileDetailsUiState(
    val open: Boolean = false,
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val detail: UserProfileDetail? = null,
)

@Suppress("LongParameterList") // Preserve the existing public state constructor and add independent tabs.
@Immutable
data class ProfileUiState(
    val profile: UserProfileUi? = null,
    val tab: ProfileTab = ProfileTab.Posts,
    val posts: ProfileTimelineUiState = ProfileTimelineUiState(),
    val favorites: ProfileTimelineUiState = ProfileTimelineUiState(),
    val media: ProfileTimelineUiState = ProfileTimelineUiState(),
    val profileLoading: Boolean = false,
    val profileError: String? = null,
    val updatingFollow: Boolean = false,
    val original: ProfileTimelineUiState = ProfileTimelineUiState(),
    val videos: ProfileTimelineUiState = ProfileTimelineUiState(),
    val liked: ProfileTimelineUiState = ProfileTimelineUiState(),
    val isSpecialFollow: Boolean = false,
    val inProfileSearchQuery: String = "",
    val inProfileSearch: ProfileTimelineUiState = ProfileTimelineUiState(),
    val details: ProfileDetailsUiState = ProfileDetailsUiState(),
    val isBlocked: Boolean = false,
    val updatingBlock: Boolean = false,
) {
    val visibleTabs: List<ProfileTab> get() = if (profile?.isSelf == true) SelfProfileTabs else PublicProfileTabs
    val visibleTab: ProfileTab get() = if (tab in visibleTabs) tab else ProfileTab.Posts

    val visibleTimeline: ProfileTimelineUiState get() = timeline(visibleTab)

    internal fun timeline(tab: ProfileTab): ProfileTimelineUiState =
        when (tab) {
            ProfileTab.Posts -> posts
            ProfileTab.Favorites -> favorites
            ProfileTab.Media -> media
            ProfileTab.Original -> original
            ProfileTab.Videos -> videos
            ProfileTab.Liked -> liked
        }
}

sealed interface ProfileAction {
    data object RetryProfile : ProfileAction

    data object OpenSettings : ProfileAction

    data class SelectTab(
        val tab: ProfileTab,
    ) : ProfileAction

    data class LoadMore(
        val tab: ProfileTab,
    ) : ProfileAction

    data class RetryTimeline(
        val tab: ProfileTab,
    ) : ProfileAction

    data class SetFollowing(
        val userId: String,
        val following: Boolean,
    ) : ProfileAction

    data class OpenFollowing(
        val userId: String,
    ) : ProfileAction

    data class OpenFollowers(
        val userId: String,
    ) : ProfileAction

    data object OpenGroupManager : ProfileAction

    data class ToggleSpecialFollow(
        val userId: String,
        val enabled: Boolean,
    ) : ProfileAction

    data class SetBlocked(
        val userId: String,
        val blocked: Boolean,
    ) : ProfileAction

    data class SearchUserPosts(
        val userId: String,
        val query: String,
    ) : ProfileAction

    data object ClearUserSearch : ProfileAction

    data object LoadMoreSearch : ProfileAction

    data class OpenAlbumPicture(
        val pictures: List<PostMedia.Picture>,
        val index: Int,
    ) : ProfileAction

    data object OpenDetails : ProfileAction

    data object DismissDetails : ProfileAction

    data object RetryDetails : ProfileAction

    data class OpenDirectMessage(
        val profile: UserProfileUi,
    ) : ProfileAction
}
