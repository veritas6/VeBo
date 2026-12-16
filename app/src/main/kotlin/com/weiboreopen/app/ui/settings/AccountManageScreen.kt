package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.trailingFooterItem
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.app.ui.components.rememberAvatarRequest
import com.weiboreopen.core.AccountSummary

// The public callback signature is part of the settings navigation contract.
@Suppress("LongParameterList")
@Composable
fun AccountManageScreen(
    accounts: List<AccountSummary>,
    onSwitchAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onRemoveAccount: (String) -> Unit,
    onRevalidateCurrent: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSignOutAll: () -> Unit = {},
) {
    var pendingRemove by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmSignOutAll by rememberSaveable { mutableStateOf(false) }
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(LocalWeiboColors.current.background)) {
        Column(Modifier.fillMaxSize()) {
            SettingsTopBar("账号管理", onBack) {
                if (accounts.isNotEmpty()) {
                    AccountTopBarActions(
                        onAddAccount = onAddAccount,
                        onRequestSignOutAll = { confirmSignOutAll = true },
                    )
                }
            }
            if (accounts.isEmpty()) {
                WeiboEmptyState("还没有账号，可添加一个账号开始使用。") {
                    WeiboButton("添加账号", onAddAccount, Modifier.heightIn(min = 48.dp))
                }
            }
            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = WeiboSpacing.large),
            ) {
                items(accounts, key = { "account:${it.id}" }, contentType = { "account-row" }) { account ->
                    AccountRow(
                        account = account,
                        onSwitch = { onSwitchAccount(account.id) },
                        onRevalidate = onRevalidateCurrent,
                        onRemove = { pendingRemove = account.id },
                    )
                }
                trailingFooterItem("security", empty = accounts.isEmpty(), contentType = "note") {
                    SettingsFootnote(
                        "账号会话通过 Android Keystore 加密保护，缓存按账号隔离。",
                        Modifier.padding(top = WeiboSpacing.small),
                    )
                }
            }
        }
    }
    AccountManageDialogs(
        accounts = accounts,
        pendingRemove = pendingRemove,
        confirmSignOutAll = confirmSignOutAll,
        onDismissRemove = { pendingRemove = null },
        onConfirmRemove = { id ->
            pendingRemove = null
            onRemoveAccount(id)
        },
        onDismissSignOutAll = { confirmSignOutAll = false },
        onConfirmSignOutAll = {
            confirmSignOutAll = false
            onSignOutAll()
        },
    )
}

@Composable
private fun AccountTopBarActions(
    onAddAccount: () -> Unit,
    onRequestSignOutAll: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .heightIn(min = WeiboSpacing.minTouchTarget)
                .clickable(role = Role.Button, onClick = onAddAccount)
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "添加账号",
                style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.accent,
            )
        }
        Box(
            Modifier
                .heightIn(min = WeiboSpacing.minTouchTarget)
                .clickable(role = Role.Button, onClick = onRequestSignOutAll)
                .padding(end = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "全部退出",
                modifier =
                    Modifier
                        .clip(CircleShape)
                        .background(colors.danger.copy(alpha = 0.12f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                style = WeiboTypography.caption.copy(fontWeight = FontWeight.Medium),
                color = colors.danger,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun AccountManageDialogs(
    accounts: List<AccountSummary>,
    pendingRemove: String?,
    confirmSignOutAll: Boolean,
    onDismissRemove: () -> Unit,
    onConfirmRemove: (String) -> Unit,
    onDismissSignOutAll: () -> Unit,
    onConfirmSignOutAll: () -> Unit,
) {
    accounts.firstOrNull { it.id == pendingRemove }?.let { account ->
        val scope = "将移除本机保存的账号 ${account.displayName}，并删除该账号的本机草稿、附件及缓存。"
        val description = if (accounts.size == 1) "$scope 同时清理未绑定账号的待处理分享。" else scope
        WeiboDestructiveDialog(
            title = "移除账号？",
            description = description,
            label = "移除",
            onDismiss = onDismissRemove,
            onConfirm = { onConfirmRemove(account.id) },
        )
    }
    if (confirmSignOutAll) {
        WeiboDestructiveDialog(
            title = "退出所有账号？",
            description = "将清除本机所有微博账号的登录状态、离线缓存、未发送草稿及附件，以及尚未领取的待处理分享。",
            label = "确认退出",
            onDismiss = onDismissSignOutAll,
            onConfirm = onConfirmSignOutAll,
        )
    }
}

@Composable
private fun AccountRow(
    account: AccountSummary,
    onSwitch: () -> Unit,
    onRevalidate: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Column(modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 64.dp)
                    .clickable(enabled = !account.active, onClick = onSwitch)
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.avatarGap),
            ) {
                AccountAvatar(account)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        account.displayName,
                        style = WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (account.active) {
                        Text(
                            "当前使用",
                            Modifier
                                .background(colors.accentSurface, RoundedCornerShape(WeiboRadius.capsule))
                                .padding(horizontal = WeiboSpacing.small, vertical = 2.dp),
                            style = WeiboTypography.caption,
                            color = colors.accent,
                        )
                    } else {
                        SettingsNote("点按切换")
                    }
                }
            }
            AccountRowActions(account, onRevalidate, onRemove)
        }
        WeiboHairlineDivider()
    }
}

@Composable
private fun AccountRowActions(
    account: AccountSummary,
    onRevalidate: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    if (account.active) {
        SocialIconButton(
            SocialGlyph.Refresh,
            onRevalidate,
            label = "重新验证账号 ${account.displayName}",
            tint = colors.textSecondary,
        )
    }
    SocialIconButton(
        SocialGlyph.Trash,
        onRemove,
        label = "移除账号 ${account.displayName}",
        tint = colors.danger,
    )
}

@Composable
private fun AccountAvatar(
    account: AccountSummary,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(if (account.active) colors.accentSurface else colors.surfaceElevated),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            account.displayName.take(1).ifBlank { "?" },
            style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (account.active) colors.accent else colors.textSecondary,
        )
        if (!account.avatarUrl.isNullOrBlank()) {
            AsyncImage(
                model = rememberAvatarRequest(account.avatarUrl),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}
