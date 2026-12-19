package com.weiboreopen.app.ui.detail

import androidx.compose.runtime.Immutable
import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.core.Author
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.StatusEditRevision
import com.weiboreopen.core.TextSpan

@Immutable
data class StatusDetailItem(
    val status: StatusCardItem,
    val longTextSpans: List<TextSpan>? = null,
    val longTextError: String? = null,
) {
    val displaySpans: List<TextSpan>
        get() = if (status.isLongText) longTextSpans ?: status.spans else status.spans

    val needsLongText: Boolean
        get() = status.isLongText && longTextSpans == null
}

@Immutable
data class CommentItem(
    val id: String,
    val author: Author,
    val spans: List<TextSpan>,
    val timeLabel: String,
    val ipLocation: String? = null,
    val likeCount: Long = 0,
    val liked: Boolean = false,
    val floor: Int? = null,
    val pictures: List<PostMedia.Picture> = emptyList(),
    val likedByAuthor: Boolean = false,
    val replies: List<CommentItem> = emptyList(),
    val replyCount: Long = 0,
) {
    val previewReplies: List<CommentItem> get() = replies.take(REPLY_PREVIEW_LIMIT)
    val totalReplies: Long get() = maxOf(replyCount, replies.size.toLong())
}

private const val REPLY_PREVIEW_LIMIT = 2

enum class CommentSort(
    val label: String,
) {
    Hot("热门评论"),
    Latest("最新评论"),
}

enum class DetailTab(
    val label: String,
) {
    Comments("评论"),
    Reposts("转发"),
    Likes("赞"),
}

@Immutable
data class SubFloorUiState(
    val floorId: String,
    val replies: List<CommentItem>? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val hasMore: Boolean = false,
    val targetReplyId: String? = null,
    val targetPreview: CommentItem? = null,
    val targetLocated: Boolean = false,
)

@Immutable
data class DetailUiState(
    val status: StatusDetailItem? = null,
    val comments: List<CommentItem> = emptyList(),
    val sort: CommentSort = CommentSort.Hot,
    val loading: Boolean = false,
    val error: String? = null,
    val hasMoreComments: Boolean = false,
    val subFloor: SubFloorUiState? = null,
    val activeTab: DetailTab = DetailTab.Comments,
    val reposts: List<StatusCardItem> = emptyList(),
    val repostsLoading: Boolean = false,
    val repostsError: String? = null,
    val hasMoreReposts: Boolean = false,
    val likes: List<Author> = emptyList(),
    val likesLoading: Boolean = false,
    val likesError: String? = null,
    val hasMoreLikes: Boolean = false,
    val editHistory: List<StatusEditRevision>? = null,
    val editHistoryLoading: Boolean = false,
    val editHistoryError: String? = null,
    val hasMoreEditHistory: Boolean = false,
    val quickReplyDraft: DraftPost? = null,
    val quickReplyReady: Boolean = false,
) {
    val selectedFloor: CommentItem?
        get() = subFloor?.let { selected -> comments.firstOrNull { it.id == selected.floorId } }
}
