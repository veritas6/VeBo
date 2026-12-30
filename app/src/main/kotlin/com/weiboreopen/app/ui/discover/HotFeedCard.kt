package com.weiboreopen.app.ui.discover

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.weiboreopen.app.AppStatusCard
import com.weiboreopen.app.LoadSlot
import com.weiboreopen.app.LocalAppWorkspace
import com.weiboreopen.app.PreparedStatusCard
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.pressScaleClickable
import com.weiboreopen.app.rememberSourceScope
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.core.CommentOrder
import com.weiboreopen.core.RichText
import com.weiboreopen.core.Status
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PREVIEW_LIMIT = 3

@Composable
internal fun HotFeedCard(card: PreparedStatusCard) {
    val app = LocalAppWorkspace.current
    val post = card.post
    if (app.hidden[post.id] == true) return
    Column {
        AppStatusCard(card)
        if (LocalReaderStyle.current.feedReading.hotCommentPreview && post.commentsCount > 0) {
            HotCommentPreview(post)
        }
    }
}

@Composable
private fun HotCommentPreview(post: Status) {
    val app = LocalAppWorkspace.current
    val scope = rememberSourceScope(app)
    var expanded by remember(post.id) { mutableStateOf(false) }
    var loading by remember(post.id) { mutableStateOf(false) }
    var comments by remember(post.id) { mutableStateOf<List<String>?>(null) }

    val preview = remember(post.id) { LoadSlot() }

    fun load() {
        if (loading) return
        loading = true
        preview.launchIn(
            scope,
            fetch = {
                when (val result = app.repository.comments(post.id, post.author.id, null, CommentOrder.Hot)) {
                    is WeiboResult.Success ->
                        withContext(Dispatchers.Default) {
                            result.value.comments.take(PREVIEW_LIMIT).map {
                                "${it.author.name}：${RichText.plainText(it.text, it.textIsRaw)}"
                            }
                        }
                    is WeiboResult.Failure -> null
                }
            },
            finish = { loading = false },
        ) { comments = it }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.xLarge)) {
        PreviewToggle(expanded, loading) {
            expanded = !expanded
            if (expanded && comments == null) load()
        }
        if (expanded) {
            val lines = comments
            when {
                loading -> WeiboLoadingSkeleton(label = "正在读取评论")
                lines == null -> WeiboErrorState("暂时无法读取评论", ::load)
                lines.isEmpty() -> WeiboEmptyState("暂无评论")
                else -> lines.forEach { PreviewLine(it) }
            }
        }
    }
}

@Composable
private fun PreviewToggle(
    expanded: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    val tint = if (loading) colors.textTertiary else colors.textSecondary
    Row(
        Modifier
            .heightIn(min = WeiboSpacing.minTouchTarget)
            .pressScaleClickable(onClick, enabled = !loading, role = Role.Button),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SocialIcon(SocialGlyph.Comment, tint)
        Text(
            if (expanded) "收起评论预览" else "查看热门评论",
            style = WeiboTypography.labelMedium,
            color = tint,
        )
    }
}

@Composable
private fun PreviewLine(text: String) {
    Text(
        text,
        modifier = Modifier.padding(bottom = WeiboSpacing.small),
        color = LocalWeiboColors.current.textSecondary,
        style = WeiboTypography.bodySecondary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}
