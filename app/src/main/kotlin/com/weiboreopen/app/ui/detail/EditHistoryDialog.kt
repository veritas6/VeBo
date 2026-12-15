package com.weiboreopen.app.ui.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.scaledBodySecondary
import com.weiboreopen.core.StatusEditRevision
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun EditHistoryDialog(
    revisions: List<StatusEditRevision>,
    loading: Boolean,
    onDismiss: () -> Unit,
    error: String? = null,
    onRetry: () -> Unit = {},
) {
    val colors = LocalWeiboColors.current
    val ordered = remember(revisions) { revisions.sortedBy { it.version } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑记录", style = WeiboTypography.titleMedium) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                ordered.forEach { revision ->
                    RevisionEntry(revision)
                    WeiboHairlineDivider()
                }
                when {
                    loading -> WeiboLoadingSkeleton(label = "正在加载编辑记录")
                    error != null -> WeiboErrorState(error, onRetry)
                    ordered.isEmpty() -> WeiboEmptyState("还没有编辑记录")
                }
            }
        },
        confirmButton = { WeiboButton("关闭", onDismiss, variant = WeiboButtonVariant.Ghost) },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
    )
}

private val revisionTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())

@Composable
private fun RevisionEntry(revision: StatusEditRevision) {
    val colors = LocalWeiboColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = WeiboSpacing.medium)) {
        val timestamp = revision.editedAt?.let(revisionTimeFormat::format)
        Text(
            listOfNotNull("版本 ${revision.version}", timestamp).joinToString(" · "),
            style = WeiboTypography.tabularCaption,
            color = colors.textSecondary,
        )
        Text(
            revision.text.ifBlank { "（无正文）" },
            Modifier.padding(top = WeiboSpacing.xSmall),
            style = LocalReaderStyle.current.scaledBodySecondary(),
            color = colors.textPrimary,
        )
    }
}
