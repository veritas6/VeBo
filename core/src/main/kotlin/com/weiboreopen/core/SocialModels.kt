package com.weiboreopen.core

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import java.time.Instant

@Immutable
data class UnreadSummary(
    val comments: Int = 0,
    val mentions: Int = 0,
    val likes: Int = 0,
    val followers: Int = 0,
    val directMessages: Int = 0,
) {
    val total: Int get() = comments + mentions + likes + followers + directMessages
}

@Immutable
enum class MessageCategory { Comments, Mentions, Likes, DirectMessages }

@Immutable
data class NotificationItem(
    val id: String,
    val category: MessageCategory,
    val actor: Author,
    val text: String,
    val targetText: String?,
    val targetStatusId: String?,
    val createdAt: Instant?,
    val picUrl: String? = null,
)

@Immutable
data class NotificationPage(
    val items: List<NotificationItem>,
    val nextCursor: String?,
)

@Immutable
data class DirectMessageThread(
    val peer: Author,
    val lastText: String,
    val updatedAt: Instant?,
    val unreadCount: Int = 0,
    val isSubscription: Boolean = false,
    val lastMessageId: String? = null,
) {
    private val display = MessageDisplay(lastText)
    val links = display.links
    val singleLink = links.onlyLink(display.body)
    val preview get() = singleLink?.label ?: display.body.ifBlank { "暂不支持的消息" }
}

@Immutable
data class DirectMessageEntry(
    val id: String,
    val senderId: String,
    val text: String,
    val createdAt: Instant?,
    val fromSelf: Boolean,
) {
    private val display = MessageDisplay(text)
    val displayText = display.body
    val links = display.links
    val singleLink = links.onlyLink(displayText)
    val tokens =
        RichText
            .messageTokens(displayText)
            .filter { match ->
                match.value.first() in "[@#" &&
                    links.none { it.start <= match.range.last && match.range.first < it.end }
            }.map { MessageToken(it.range.first, it.value) }
            .toList()
}

@Immutable
data class MessageToken(
    val start: Int,
    val text: String,
) {
    val end get() = start + text.length
    val isEmoji get() = text.startsWith('[')
}

@Immutable
data class UserPage(
    val users: List<UserProfile>,
    val nextPage: Int?,
)

@Immutable
data class StatusEditRevision(
    val version: Int?,
    val text: String,
    val editedAt: Instant?,
    val isVisibilityChange: Boolean = false,
)

@Immutable
data class EditHistoryPage(
    val revisions: List<StatusEditRevision>,
    val nextPage: Int? = null,
    val total: Int? = null,
)

@Immutable
@Serializable
enum class PostVisibility(
    val apiValue: String,
    val label: String,
) {
    Public("0", "公开"),
    Followers("10", "仅粉丝"),
    CloseFriends("6", "好友圈"),
    OnlyMe("1", "仅自己"),
}

@Immutable
enum class UserTimelineFilter(
    val feature: String,
    val label: String,
) {
    All("0", "全部"),
    Original("1", "原创"),
    Images("2", "相册"),
    Videos("3", "视频"),
}

@Immutable
enum class TimelineContentFilter { All, OriginalOnly, ImagesOnly, VideosOnly }

@Immutable
data class BrowseHistoryItem(
    val status: Status,
    val viewedAtMs: Long,
)

@Immutable
data class AccountSummary(
    val id: String,
    val uid: String?,
    val displayName: String,
    val avatarUrl: String?,
    val savedAtEpochMs: Long,
    val active: Boolean,
)
