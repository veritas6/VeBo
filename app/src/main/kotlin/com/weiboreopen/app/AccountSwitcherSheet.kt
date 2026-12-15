package com.weiboreopen.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSheetDragHandle
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.AccountSummary

private val ActiveAccountGreen = Color(0xFF2EBD59)
private val LightAddButtonFill = Color(0xFFEDF1F4)

@Composable
internal fun AccountSwitcherSheet(modifier: Modifier = Modifier) {
    val app = LocalAppWorkspace.current
    val reduced = rememberReducedMotion()
    BackHandler(app.accountSwitcherOpen) { app.accountSwitcherOpen = false }
    Box(modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = app.accountSwitcherOpen,
            enter = if (reduced) EnterTransition.None else fadeIn(),
            exit = if (reduced) ExitTransition.None else fadeOut(),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .clickable { app.accountSwitcherOpen = false },
            )
        }
        AnimatedVisibility(
            visible = app.accountSwitcherOpen,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = if (reduced) EnterTransition.None else slideInVertically(Motion.Standard.spec()) { it },
            exit = if (reduced) ExitTransition.None else slideOutVertically(Motion.Standard.spec()) { it },
        ) {
            AccountSwitcherPanel(app)
        }
    }
}

@Composable
private fun AccountSwitcherPanel(app: AppWorkspace) {
    val colors = LocalWeiboColors.current
    val state by app.model.state.collectAsState()
    val drag = rememberSheetDrag { app.accountSwitcherOpen = false }
    Surface(
        Modifier
            .graphicsLayer { translationY = drag.offset }
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .navigationBarsPadding()
            .semantics { contentDescription = "账号切换面板" }
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        color = colors.glassSheet,
        shape = RoundedCornerShape(26.dp),
        border = BorderStroke(0.75.dp, colors.glassBorder),
        shadowElevation = 14.dp,
    ) {
        AccountSwitcherContent(
            accounts = state.accounts,
            loggedIn = state.loggedIn,
            drag = drag,
            actions =
                AccountSheetActions(
                    onSwitch = { id ->
                        app.accountSwitcherOpen = false
                        app.drawerOpen = false
                        app.model.switchAccount(id)
                        app.notice("正在切换账号…")
                    },
                    onAdd = {
                        app.accountSwitcherOpen = false
                        app.drawerOpen = false
                        app.navigate(AppPage.Login(addAccount = true))
                    },
                    onManage = {
                        app.accountSwitcherOpen = false
                        app.drawerOpen = false
                        app.navigate(AppPage.AccountManager)
                    },
                    onClose = { app.accountSwitcherOpen = false },
                ),
        )
    }
}

private class AccountSheetActions(
    val onSwitch: (String) -> Unit,
    val onAdd: () -> Unit,
    val onManage: () -> Unit,
    val onClose: () -> Unit,
)

@Composable
private fun AccountSwitcherContent(
    accounts: List<AccountSummary>,
    loggedIn: Boolean,
    drag: SheetDrag,
    actions: AccountSheetActions,
) {
    val list = rememberLazyListState()
    val colors = LocalWeiboColors.current
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Column(Modifier.sheetHeader(drag)) {
            WeiboSheetDragHandle()
            AccountSwitcherHeader(
                hasAccounts = accounts.isNotEmpty(),
                onManage = actions.onManage,
                onClose = actions.onClose,
            )
        }
        WeiboHairlineDivider()
        if (accounts.isNotEmpty()) {
            LazyColumn(
                Modifier
                    .sheetList(drag, list)
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .padding(vertical = 8.dp),
                state = list,
            ) {
                items(accounts, key = { "switcher:${it.id}" }, contentType = { "account" }) { account ->
                    AccountSwitcherRow(account, onClick = { if (!account.active) actions.onSwitch(account.id) })
                }
            }
        } else {
            Text(
                if (loggedIn) "当前会话尚未同步账号信息" else "尚未登录微博账号",
                Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                style = WeiboTypography.bodySecondary,
                color = colors.textSecondary,
            )
        }
        Spacer(Modifier.height(4.dp))
        AccountSwitcherAddButton(actions.onAdd)
    }
}

@Composable
private fun AccountSwitcherHeader(
    hasAccounts: Boolean,
    onManage: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 6.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "账号",
            Modifier.weight(1f),
            style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
        )
        if (hasAccounts) {
            Box(
                Modifier
                    .heightIn(min = WeiboSpacing.minTouchTarget)
                    .clickable(role = Role.Button, onClick = onManage)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("管理", style = WeiboTypography.labelMedium, color = colors.textSecondary)
            }
        }
        SocialIconButton(SocialGlyph.Close, onClose, label = "关闭账号面板", tint = colors.textPrimary)
    }
}

@Composable
private fun AccountSwitcherAddButton(onAdd: () -> Unit) {
    val colors = LocalWeiboColors.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(if (colors.isDark) colors.surfaceElevated else LightAddButtonFill)
            .border(BorderStroke(0.75.dp, colors.borderSubtle), CircleShape)
            .clickable(role = Role.Button, onClick = onAdd),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "添加账号",
            style = WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
        )
    }
}

@Composable
private fun AccountSwitcherRow(
    account: AccountSummary,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(enabled = !account.active, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AccountSwitcherAvatar(account)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                account.displayName,
                style = WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.Bold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (account.active) "当前使用" else "点按切换",
                style = WeiboTypography.caption,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (account.active) {
            Box(
                Modifier.size(22.dp).background(ActiveAccountGreen, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                SocialIcon(SocialGlyph.Check, Color.White, Modifier.size(13.dp))
            }
        }
    }
}

@Composable
private fun AccountSwitcherAvatar(account: AccountSummary) {
    val colors = LocalWeiboColors.current
    Box(
        Modifier.size(44.dp).clip(CircleShape).background(colors.surfaceElevated),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            account.displayName.take(1).ifBlank { "?" },
            style = WeiboTypography.titleMedium,
            color = colors.textSecondary,
        )
        if (!account.avatarUrl.isNullOrBlank()) {
            AsyncImage(
                model = account.avatarUrl,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}
