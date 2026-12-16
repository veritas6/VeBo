package com.weiboreopen.app.ui.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weiboreopen.app.HomeHeader
import com.weiboreopen.app.LocalHomeDockPadding
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.ParallaxSwipeBackContainer
import com.weiboreopen.app.design.PressMenuState
import com.weiboreopen.app.design.SwipeBackOptions
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboDropdownMenu
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboPressMenu
import com.weiboreopen.app.design.WeiboPullToRefreshBox
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.pressScaleClickable
import com.weiboreopen.app.design.trailingFooterItem
import com.weiboreopen.app.ui.components.AuthorAvatar
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.MessageCategory
import com.weiboreopen.core.NotificationItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun MessagesScreen(
    state: MessagesUiState,
    onAction: (MessagesAction) -> Unit,
    modifier: Modifier = Modifier,
    retapSequence: Int = 0,
    retapRefresh: Boolean = false,
) {
    val colors = LocalWeiboColors.current
    val category = state.activeCategory
    val categoryState = rememberSaveableStateHolder()
    val queries = MessageCategory.entries.map { rememberSaveable { mutableStateOf("") } }
    val searches = MessageCategory.entries.map { rememberSaveable { mutableStateOf(false) } }
    var query by queries[category.ordinal]
    var searching by searches[category.ordinal]
    val filtered = state.filtered(query)
    val overview = category == MessageCategory.DirectMessages
    val backToOverview = { onAction(MessagesAction.SelectCategory(MessageCategory.DirectMessages)) }
    val nested = searching || !overview || state.subscriptionOnly
    val back = {
        when {
            searching -> {
                searching = false
                query = ""
            }
            !overview -> backToOverview()
            else -> onAction(MessagesAction.ToggleSubscriptionOnly)
        }
    }
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(colors.background)) {
        key(category, searching, state.subscriptionOnly) {
            ParallaxSwipeBackContainer(
                onBack = back,
                options = SwipeBackOptions(enabled = nested, animateEnter = false),
            ) { exit ->
                Column(Modifier.fillMaxSize().background(colors.background)) {
                    MessagesPageHeader(state, onAction, exit) {
                        searching = !searching
                        if (!searching) query = ""
                    }
                    if (searching) {
                        com.weiboreopen.app.ui.components.CompactSearchField(
                            query,
                            { query = it },
                            "搜索已加载消息",
                            Modifier.padding(12.dp),
                        )
                    }
                    categoryState.SaveableStateProvider(category.name) {
                        MessagesCategoryList(
                            category = category,
                            state = state,
                            filtered = filtered,
                            retapSequence = retapSequence,
                            retapRefresh = retapRefresh,
                            onAction = onAction,
                        )
                    }
                }
            }
        }
    }
}

@Suppress("LongParameterList") // Bundles list rendering with retap scroll/refresh state cleanly.
@Composable
private fun MessagesCategoryList(
    category: MessageCategory,
    state: MessagesUiState,
    filtered: MessagesUiState,
    retapSequence: Int,
    retapRefresh: Boolean,
    onAction: (MessagesAction) -> Unit,
) {
    val listState = rememberLazyListState()
    var handledRetap by remember(category) { mutableStateOf(retapSequence) }
    LaunchedEffect(retapSequence) {
        if (retapSequence > handledRetap) {
            handledRetap = retapSequence
            if (listState.layoutInfo.totalItemsCount > 0) listState.animateScrollToItem(0)
            if (retapRefresh) onAction(MessagesAction.Refresh(category))
        }
    }
    val overview = category == MessageCategory.DirectMessages
    val activeList = if (overview) state.threads else state.notifications
    val pullEnabled = if (overview) state.threads.retryAllowed else true
    val refreshingExisting =
        (activeList.loading || (overview && state.initializingOverview)) &&
            !activeList.appending &&
            activeList.items.isNotEmpty()
    WeiboPullToRefreshBox(
        isRefreshing = refreshingExisting,
        onRefresh = { onAction(MessagesAction.Refresh(category)) },
        enabled = pullEnabled,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(bottom = LocalHomeDockPadding.current),
        ) {
            if (overview) {
                item(
                    key = "notification-hub",
                    contentType = "notification-hub",
                ) { NotificationHub(state, onAction) }
                threadRows(filtered, onAction)
            } else {
                notificationRows(filtered, onAction)
            }
        }
    }
}

@Composable
private fun MessagesPageHeader(
    state: MessagesUiState,
    onAction: (MessagesAction) -> Unit,
    back: () -> Unit,
    search: () -> Unit,
) {
    val category = state.activeCategory
    if (category == MessageCategory.DirectMessages) {
        HomeHeader("消息") {
            HeaderIcon(SocialGlyph.Search, search)
            SocialIconButton(
                SocialGlyph.ReadAll,
                { onAction(MessagesAction.MarkAllRead) },
                enabled =
                    !state.threads.loading &&
                        (state.unread.total > 0 || state.threads.items.any { it.unreadCount > 0 }),
            )
            MessageFilterMenu(state, onAction)
        }
    } else {
        MessageHeader(state.categoryLabel(category), SocialGlyph.Back, back) {
            HeaderIcon(SocialGlyph.Search, search)
            if (state.mutedStatusIds.isNotEmpty()) {
                HeaderIcon(SocialGlyph.Filter, { onAction(MessagesAction.ToggleShowMuted) })
            }
        }
    }
}

@Composable
private fun MessageFilterMenu(
    state: MessagesUiState,
    onAction: (MessagesAction) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        HeaderIcon(SocialGlyph.More, { open = true })
        WeiboDropdownMenu(open, { open = false }) {
            DropdownMenuItem(
                text = { Text(if (state.hideSubscriptionThreads) "显示订阅号" else "隐藏订阅号") },
                onClick = {
                    onAction(MessagesAction.ToggleHideSubscriptions(!state.hideSubscriptionThreads))
                    open = false
                },
            )
            DropdownMenuItem(
                text = { Text(if (state.subscriptionOnly) "返回全部会话" else "仅查看订阅号") },
                onClick = {
                    onAction(MessagesAction.ToggleSubscriptionOnly)
                    open = false
                },
            )
        }
    }
}

@Composable
private fun NotificationHub(
    state: MessagesUiState,
    onAction: (MessagesAction) -> Unit,
) {
    val colors = LocalWeiboColors.current
    Column(Modifier.fillMaxWidth()) {
        NotificationCategoryBar(state, onAction)
        Text(
            "私信",
            Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 6.dp).semantics { heading() },
            style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textSecondary,
        )
    }
}

@Composable
private fun NotificationCategoryBar(
    state: MessagesUiState,
    onAction: (MessagesAction) -> Unit,
) {
    val colors = LocalWeiboColors.current
    val categories = listOf(MessageCategory.Mentions, MessageCategory.Comments, MessageCategory.Likes)
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        categories.forEachIndexed { index, category ->
            NotificationCategoryRow(state, category) { onAction(MessagesAction.SelectCategory(category)) }
            if (index <
                categories.lastIndex
            ) {
                WeiboHairlineDivider(Modifier.padding(start = 56.dp))
            } else {
                WeiboHairlineDivider()
            }
        }
    }
}

@Composable
private fun NotificationCategoryRow(
    state: MessagesUiState,
    category: MessageCategory,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    val combinedLabel = state.categoryLabel(category)
    val count = combinedLabel.substringAfterLast(' ', "").toIntOrNull()
    val label = if (count == null) combinedLabel else combinedLabel.substringBeforeLast(' ')
    val glyph =
        when (category) {
            MessageCategory.Mentions -> SocialGlyph.At
            MessageCategory.Likes -> SocialGlyph.Like
            else -> SocialGlyph.Comment
        }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .pressScaleClickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics { text = AnnotatedString(combinedLabel) }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SocialIcon(glyph, colors.textPrimary, Modifier.size(22.dp))
        Text(
            label,
            Modifier.weight(1f),
            style = WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.Medium),
            color = colors.textPrimary,
        )
        if (count != null) UnreadPill(count)
        SocialIcon(SocialGlyph.ChevronRight, colors.textTertiary, Modifier.size(16.dp))
    }
}

@Composable
internal fun MessageHeader(
    title: String,
    glyph: SocialGlyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    val colors = LocalWeiboColors.current
    Column(modifier.fillMaxWidth().background(colors.surface)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (glyph == SocialGlyph.Back) HeaderIcon(glyph, onClick)
            Text(
                title,
                Modifier.weight(1f).padding(start = if (glyph == SocialGlyph.Back) 4.dp else 8.dp),
                style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
            )
            if (glyph != SocialGlyph.Back) HeaderIcon(glyph, onClick)
            trailing()
        }
        WeiboHairlineDivider()
    }
}

@Composable
internal fun HeaderIcon(
    glyph: SocialGlyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SocialIconButton(glyph, onClick, modifier)
}

private fun LazyListScope.notificationRows(
    state: MessagesUiState,
    onAction: (MessagesAction) -> Unit,
) {
    val list = state.notifications
    if (state.showMutedMessages) {
        item(key = "muted-heading", contentType = "heading") {
            Text("已屏蔽的微博消息（本机）", Modifier.padding(16.dp), style = WeiboTypography.bodySecondary)
        }
    }
    items(list.items, key = { "msg:${it.id}" }, contentType = { "notification" }) { entry ->
        Column {
            NotificationRow(entry, onAction)
            if (state.showMutedMessages) {
                entry.targetStatusId?.let { id ->
                    WeiboButton(
                        "恢复此微博消息",
                        { onAction(MessagesAction.RestoreMutedStatus(id)) },
                        Modifier.padding(horizontal = 16.dp),
                        WeiboButtonVariant.Ghost,
                    )
                }
            }
        }
    }
    messageFooter(list, list.items.isEmpty(), state.activeCategory, onAction)
}

private fun LazyListScope.threadRows(
    state: MessagesUiState,
    onAction: (MessagesAction) -> Unit,
) {
    val threads = state.visibleThreads
    if (state.subscriptionOnly) {
        item(key = "subscriptions-heading", contentType = "heading") {
            WeiboButton(
                "订阅号 · 返回全部会话",
                { onAction(MessagesAction.ToggleSubscriptionOnly) },
                Modifier.padding(horizontal = 12.dp),
                WeiboButtonVariant.Ghost,
            )
        }
    }
    itemsIndexed(threads, key = {
        _,
        thread,
        ->
        "dm:" + thread.peer.id
    }, contentType = { _, _ -> "dm-thread" }) { index, thread ->
        val colors = LocalWeiboColors.current
        Column(Modifier.fillMaxWidth().background(colors.surface)) {
            if (index == 0) WeiboHairlineDivider()
            ThreadRow(thread, onAction)
            if (index < threads.lastIndex) {
                WeiboHairlineDivider(Modifier.padding(start = 70.dp))
            } else {
                WeiboHairlineDivider()
            }
        }
    }
    messageFooter(
        state.threads,
        state.visibleThreads.isEmpty(),
        state.activeCategory,
        onAction,
        initializing = state.initializingOverview,
    )
}

@Suppress("LongParameterList") // Footer coordinates loading, error recovery, pagination, and empty state.
private fun LazyListScope.messageFooter(
    list: MessageListState<*>,
    empty: Boolean,
    category: MessageCategory,
    onAction: (MessagesAction) -> Unit,
    initializing: Boolean = false,
) {
    val waitingInitial = list.loading || initializing
    trailingFooterItem("feedback", empty = empty) {
        when {
            waitingInitial && empty -> WeiboLoadingSkeleton(label = "正在加载消息")
            list.loading && list.appending -> WeiboLoadingSkeleton(label = "正在加载更多消息")
            list.error != null -> MessageErrorFooter(list.error, list.retryAllowed, category, onAction)
            list.hasMore ->
                WeiboButton(
                    "加载更多",
                    { onAction(MessagesAction.LoadMore(category)) },
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp),
                    WeiboButtonVariant.Ghost,
                )
            empty && !waitingInitial -> WeiboEmptyState(category.emptyMessage)
        }
    }
}

@Composable
private fun MessageErrorFooter(
    error: String,
    retryAllowed: Boolean,
    category: MessageCategory,
    onAction: (MessagesAction) -> Unit,
) {
    WeiboErrorState(
        error,
        {
            val action =
                if (category == MessageCategory.DirectMessages) {
                    MessagesAction.Refresh(category)
                } else {
                    MessagesAction.Retry(category)
                }
            onAction(action)
        },
        retryAllowed = retryAllowed,
    ) {
        if (category == MessageCategory.DirectMessages) {
            WeiboButton(
                "打开微博网页版私信",
                { onAction(MessagesAction.OpenDirectMessageWeb) },
                variant = if (retryAllowed) WeiboButtonVariant.Tonal else WeiboButtonVariant.Primary,
            )
        }
    }
}

private val MessageCategory.emptyMessage: String
    get() =
        when (this) {
            MessageCategory.Comments -> "暂时没有新评论"
            MessageCategory.Mentions -> "暂时没有提到你的内容"
            MessageCategory.Likes -> "暂时没有新的点赞"
            MessageCategory.DirectMessages -> "暂时没有私信会话"
        }

@Composable
private fun NotificationRow(
    entry: NotificationItem,
    onAction: (MessagesAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Column(modifier.fillMaxWidth().background(colors.surface)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AuthorAvatar(entry.actor, 38.dp)
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .clickable { onAction(MessagesAction.OpenUser(entry.actor.id)) },
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        entry.actor.name,
                        style = WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    MessageTime(entry.createdAt)
                }
            }
            Text(entry.text, style = WeiboTypography.bodyPrimary, color = colors.textPrimary)
            val targetId = entry.targetStatusId?.takeIf(String::isNotBlank)
            val excerpt = entry.targetText?.takeIf(String::isNotBlank)
            if (excerpt != null || targetId != null) {
                TargetExcerpt(excerpt ?: "查看原微博", targetId, onAction)
            }
        }
        WeiboHairlineDivider()
    }
}

@Composable
private fun TargetExcerpt(
    text: String,
    id: String?,
    onAction: (MessagesAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.quote)
    val click =
        if (id != null) {
            Modifier.clickable { onAction(MessagesAction.OpenStatus(id)) }
        } else {
            Modifier
        }
    Text(
        text,
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceElevated)
            .then(click)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        color = colors.textSecondary,
        style = WeiboTypography.bodySecondary,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun ThreadRow(
    thread: DirectMessageThread,
    onAction: (MessagesAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val style = LocalReaderStyle.current
    val menu = remember(thread.peer.id) { PressMenuState() }
    var confirmDelete by remember(thread.peer.id) { mutableStateOf(false) }
    Box(modifier.fillMaxWidth().then(menu.pressObserver)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .pressScaleClickable(
                    role = Role.Button,
                    onClick = { onAction(MessagesAction.OpenThread(thread)) },
                    onLongClick = menu::open,
                    onLongClickLabel = "会话选项",
                    hapticFeedbackEnabled = style.mediaReading.hapticsEnabled,
                ).padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AuthorAvatar(thread.peer, 44.dp)
            ThreadRowSummary(thread, style.feedReading.unreadBadges.directMessages, Modifier.weight(1f))
        }
        ThreadRowDeleteMenu(
            peerName = thread.peer.name,
            menu = menu,
            confirmDelete = confirmDelete,
            onRequestDelete = {
                menu.dismiss()
                confirmDelete = true
            },
            onDismissDelete = { confirmDelete = false },
            onConfirmDelete = {
                confirmDelete = false
                onAction(MessagesAction.DeleteThread(thread))
            },
        )
    }
}

@Composable
private fun ThreadRowSummary(
    thread: DirectMessageThread,
    showUnreadBadge: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                thread.peer.name,
                Modifier.weight(1f),
                style = WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            MessageTime(thread.updatedAt)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                thread.preview,
                Modifier.weight(1f),
                style = WeiboTypography.bodySecondary.copy(fontSize = 14.sp, fontWeight = FontWeight.Normal),
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (thread.unreadCount > 0 && showUnreadBadge) {
                UnreadPill(
                    thread.unreadCount,
                    Modifier.semantics {
                        contentDescription = "${thread.peer.name} 未读 ${thread.unreadCount} 条"
                    },
                )
            }
        }
    }
}

@Composable
private fun BoxScope.ThreadRowDeleteMenu(
    peerName: String,
    menu: PressMenuState,
    confirmDelete: Boolean,
    onRequestDelete: () -> Unit,
    onDismissDelete: () -> Unit,
    onConfirmDelete: () -> Unit,
) {
    WeiboPressMenu(menu) {
        DropdownMenuItem(
            text = { Text("删除会话", color = LocalWeiboColors.current.danger) },
            onClick = onRequestDelete,
        )
    }
    if (confirmDelete) {
        WeiboDestructiveDialog(
            title = "删除私信会话？",
            description = "将删除与 $peerName 的会话及消息记录，删除后无法恢复。",
            label = "删除会话",
            onDismiss = onDismissDelete,
            onConfirm = onConfirmDelete,
        )
    }
}

@Composable
private fun UnreadPill(
    count: Int,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Box(
        modifier
            .widthIn(min = 22.dp)
            .background(colors.accent, CircleShape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(count.toString(), color = colors.onAccent, style = WeiboTypography.tabularCaption)
    }
}

private val MessageTimeFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm")

@Composable
internal fun MessageTime(
    time: Instant?,
    modifier: Modifier = Modifier,
) {
    if (time != null) {
        Text(
            MessageTimeFormat.format(time.atZone(ZoneId.systemDefault())),
            modifier,
            style = WeiboTypography.tabularCaption,
            color = LocalWeiboColors.current.textTertiary,
        )
    }
}
