package com.weiboreopen.app.ui.detail

import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.rememberReducedMotion

enum class CommentMenuAction(
    val label: String,
    val danger: Boolean = false,
) {
    Reply("回复"),
    Repost("转发"),
    Copy("复制"),
    Report("投诉", danger = true),
}

@Immutable
data class CommentMenuTarget(
    val comment: CommentItem,
    val rootFloor: CommentItem? = null,
)

private const val DIALOG_FADE_MS = 120
private const val COMMENT_REPORT_TYPE = "2"
private const val COMMENT_REPORT_FROM = "1FFFF96039"

internal fun CommentItem.plainBody(): String = spans.joinToString("") { it.text }.trim()

internal fun commentRepostPrefill(target: CommentMenuTarget): String {
    val body = target.comment.plainBody()
    val own = "//@${target.comment.author.name}:$body"
    val root = target.rootFloor?.takeUnless { it.id == target.comment.id } ?: return own
    val rootPrefix = "//@${root.author.name}:"
    return if (body.contains(rootPrefix)) own else "$own $rootPrefix${root.plainBody()}"
}

internal fun commentReportUrl(commentId: String): String? {
    if (commentId.isBlank() || !commentId.all { it in '0'..'9' }) return null
    return Uri
        .Builder()
        .scheme("https")
        .authority("service.account.weibo.com")
        .path("/reportspam")
        .appendQueryParameter("rid", commentId)
        .appendQueryParameter("type", COMMENT_REPORT_TYPE)
        .appendQueryParameter("from", COMMENT_REPORT_FROM)
        .build()
        .toString()
}

@Composable
fun CommentActionDialog(
    target: CommentMenuTarget,
    onSelect: (CommentMenuAction) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val reducedMotion = rememberReducedMotion()
    var revealed by remember(target.comment.id) { mutableStateOf(reducedMotion) }
    LaunchedEffect(target.comment.id, reducedMotion) { revealed = true }
    val alpha by animateFloatAsState(
        targetValue = if (revealed) 1f else 0f,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else DIALOG_FADE_MS),
        label = "commentActionDialogAlpha",
    )
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier =
                modifier
                    .padding(horizontal = WeiboSpacing.xLarge)
                    .widthIn(min = 260.dp, max = 320.dp)
                    .fillMaxWidth()
                    .graphicsLayer { this.alpha = alpha }
                    .testTag("comment-action-dialog"),
            shape = RoundedCornerShape(WeiboRadius.sheet),
            color = colors.glassSheet,
            contentColor = colors.textPrimary,
            border = BorderStroke(0.5.dp, colors.borderSubtle),
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.fillMaxWidth().padding(vertical = WeiboSpacing.xSmall)) {
                CommentMenuAction.entries.forEachIndexed { index, action ->
                    if (index > 0) {
                        WeiboHairlineDivider(Modifier.padding(horizontal = WeiboSpacing.large))
                    }
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = WeiboSpacing.menuRow)
                                .clickable(role = Role.Button, onClickLabel = action.label) { onSelect(action) }
                                .padding(horizontal = WeiboSpacing.xLarge, vertical = WeiboSpacing.medium),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = action.label,
                            color = if (action.danger) colors.danger else colors.textPrimary,
                            style = WeiboTypography.actionLabel,
                        )
                    }
                }
            }
        }
    }
}
