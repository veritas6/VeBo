package com.weiboreopen.app.ui.components

import androidx.compose.runtime.Immutable
import com.weiboreopen.app.media.MediaPreviewMetadata
import com.weiboreopen.core.ArticlePreview
import com.weiboreopen.core.Author
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.TextSpan
import com.weiboreopen.core.articleDisplaySpans

@Immutable
data class StatusCardItem(
    val id: String,
    val author: Author,
    val timeLabel: String,
    val spans: List<TextSpan>,
    val ipLocation: String? = null,
    val source: String? = null,
    val editLabel: String? = null,
    val isLongText: Boolean = false,
    val media: List<PostMedia> = emptyList(),
    val mediaMetadata: Map<Int, MediaPreviewMetadata> = emptyMap(),
    val quote: StatusQuote? = null,
    val engagement: StatusEngagement = StatusEngagement(),
    val inlineText: InlineFullText? = null,
    val article: ArticlePreview? = null,
) {
    val visibleSpans = spans.articleDisplaySpans(article)
}

@Immutable
data class InlineFullText(
    val expanded: Boolean,
    val loading: Boolean,
    val failed: Boolean,
    val onToggle: () -> Unit,
)

@Immutable
sealed interface StatusQuote {
    @Immutable
    data class Visible(
        val status: StatusCardItem,
    ) : StatusQuote

    data object Unavailable : StatusQuote
}

@Immutable
data class StatusEngagement(
    val reposts: Long = 0,
    val comments: Long = 0,
    val likes: Long = 0,
    val favorites: Long? = null,
    val liked: Boolean = false,
    val favorited: Boolean = false,
)

enum class StatusAction {
    Repost,
    Comment,
    Like,
    Favorite,
}

enum class StatusRemoval {
    Hide,
    MuteAuthor,
    MuteKeyword,
}
