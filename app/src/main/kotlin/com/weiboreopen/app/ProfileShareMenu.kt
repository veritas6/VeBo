package com.weiboreopen.app

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboDropdownMenu
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.WEIBO_HOME

@Composable
internal fun ProfileShareMenu(
    uid: String,
    displayName: String? = null,
    canBlock: Boolean = false,
    isBlocked: Boolean = false,
    updatingBlock: Boolean = false,
    onSetBlocked: ((Boolean) -> Unit)? = null,
) {
    val app = LocalAppWorkspace.current
    val colors = LocalWeiboColors.current
    var open by remember(uid) { mutableStateOf(false) }
    var confirmingBlock by remember(uid) { mutableStateOf<Boolean?>(null) }
    Box {
        SocialIconButton(SocialGlyph.More, { open = true }, label = "作者更多")
        WeiboDropdownMenu(open, { open = false }) {
            DropdownMenuItem(
                text = { Text("分享用户", color = colors.textPrimary) },
                onClick = {
                    open = false
                    app.shareText("${WEIBO_HOME}u/${Uri.encode(uid)}", "分享用户")
                },
            )
            if (canBlock && onSetBlocked != null) {
                val targetBlocked = !isBlocked
                DropdownMenuItem(
                    text = {
                        Text(
                            if (isBlocked) "解除黑名单" else "加入黑名单",
                            color = if (isBlocked) colors.textPrimary else colors.danger,
                        )
                    },
                    enabled = !updatingBlock,
                    onClick = {
                        open = false
                        confirmingBlock = targetBlocked
                    },
                )
            }
        }
    }
    confirmingBlock?.let { targetBlocked ->
        ProfileBlockConfirmDialog(
            displayName = displayName,
            blocking = targetBlocked,
            onDismiss = { confirmingBlock = null },
            onConfirm = {
                confirmingBlock = null
                onSetBlocked?.invoke(targetBlocked)
            },
        )
    }
}

@Composable
internal fun ProfileBlockConfirmDialog(
    displayName: String?,
    blocking: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val target = displayName?.takeIf(String::isNotBlank) ?: "该用户"
    if (blocking) {
        WeiboDestructiveDialog(
            title = "拉黑 $target？",
            description = "拉黑后将不再看到对方微博，并自动解除关注关系。",
            label = "拉黑",
            onDismiss = onDismiss,
            onConfirm = onConfirm,
        )
    } else {
        val colors = LocalWeiboColors.current
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("解除黑名单？", style = WeiboTypography.titleMedium) },
            text = { Text("确认将 $target 移出黑名单。", style = WeiboTypography.bodySecondary) },
            dismissButton = { WeiboButton("取消", onDismiss, variant = WeiboButtonVariant.Ghost) },
            confirmButton = { WeiboButton("解除黑名单", onConfirm, variant = WeiboButtonVariant.Primary) },
            containerColor = colors.surface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            shape = RoundedCornerShape(WeiboRadius.sheet),
        )
    }
}
