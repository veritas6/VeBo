package com.weiboreopen.app.ui.messages

import androidx.compose.runtime.Immutable
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.MessageCategory
import com.weiboreopen.core.NotificationItem
import com.weiboreopen.core.UnreadSummary

@Immutable
data class MessageListState<T>(
    val items: List<T> = emptyList(),
    val loading: Boolean = false,
    val appending: Boolean = false,
    val error: String? = null,
    val hasMore: Boolean = false,
    val retryAllowed: Boolean = true,
)

@Immutable
data class MessagesUiState(
    val activeCategory: MessageCategory = MessageCategory.DirectMessages,
    val unread: UnreadSummary = UnreadSummary(),
    val comments: MessageListState<NotificationItem> = MessageListState(),
    val mentions: MessageListState<NotificationItem> = MessageListState(),
    val likes: MessageListState<NotificationItem> = MessageListState(),
    val threads: MessageListState<DirectMessageThread> = MessageListState(),
    val hideSubscriptionThreads: Boolean = false,
    val subscriptionOnly: Boolean = false,
    val mutedStatusIds: Set<String> = emptySet(),
    val showMutedMessages: Boolean = false,
    val unreadBadges: com.weiboreopen.core.UnreadBadgePreferences = com.weiboreopen.core.UnreadBadgePreferences(),
    val initializingOverview: Boolean = false,
) {
    val visibleThreads: List<DirectMessageThread>
        get() =
            threads.items.filter {
                if (subscriptionOnly) it.isSubscription else !hideSubscriptionThreads || !it.isSubscription
            }

    val notifications: MessageListState<NotificationItem>
        get() {
            val list = rawNotifications(activeCategory)
            return list.copy(items = list.items.filter { (it.targetStatusId in mutedStatusIds) == showMutedMessages })
        }

    internal fun rawNotifications(category: MessageCategory): MessageListState<NotificationItem> =
        when (category) {
            MessageCategory.Comments -> comments
            MessageCategory.Mentions -> mentions
            MessageCategory.Likes -> likes
            MessageCategory.DirectMessages -> MessageListState()
        }

    fun filtered(query: String): MessagesUiState {
        val term = query.trim()
        if (term.isEmpty()) return this

        fun MessageListState<NotificationItem>.matching() =
            copy(
                items =
                    items.filter {
                        it.text.contains(term, true) ||
                            it.actor.name.contains(term, true) ||
                            it.targetText.orEmpty().contains(term, true)
                    },
            )
        return copy(
            comments = comments.matching(),
            mentions = mentions.matching(),
            likes = likes.matching(),
            threads =
                threads.copy(
                    items =
                        threads.items.filter {
                            it.peer.name.contains(term, true) ||
                                it.lastText.contains(term, true) ||
                                it.preview.contains(term, true)
                        },
                ),
        )
    }

    fun categoryLabel(category: MessageCategory): String {
        val unread = unreadBadges.apply(unread)
        val (label, count) =
            when (category) {
                MessageCategory.Comments -> "评论" to unread.comments
                MessageCategory.Mentions -> "@我的" to unread.mentions
                MessageCategory.Likes -> "赞" to unread.likes
                MessageCategory.DirectMessages -> "私信" to unread.directMessages
            }
        return if (count > 0) "$label $count" else label
    }
}

sealed interface MessagesAction {
    data object MarkAllRead : MessagesAction

    data object OpenDirectMessageWeb : MessagesAction

    data class SelectCategory(
        val category: MessageCategory,
    ) : MessagesAction

    data class Refresh(
        val category: MessageCategory,
    ) : MessagesAction

    data class Retry(
        val category: MessageCategory,
    ) : MessagesAction

    data class LoadMore(
        val category: MessageCategory,
    ) : MessagesAction

    data class OpenStatus(
        val id: String,
    ) : MessagesAction

    data class OpenUser(
        val uid: String,
    ) : MessagesAction

    data class OpenThread(
        val thread: DirectMessageThread,
    ) : MessagesAction

    data class DeleteThread(
        val thread: DirectMessageThread,
    ) : MessagesAction

    data object ToggleSubscriptionOnly : MessagesAction

    data object ToggleShowMuted : MessagesAction

    data class RestoreMutedStatus(
        val id: String,
    ) : MessagesAction

    data class ToggleHideSubscriptions(
        val enabled: Boolean,
    ) : MessagesAction
}
