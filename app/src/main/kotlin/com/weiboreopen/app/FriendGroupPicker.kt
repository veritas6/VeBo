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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSheetDragHandle
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.FeedGroup
import kotlinx.coroutines.launch

private const val GROUP_SHEET_MAX_HEIGHT_RATIO = 0.56f

/** A bounded, scrollable list independent of the fixed app drawer. */
@Composable
internal fun FriendGroupPicker() {
    val app = LocalAppWorkspace.current
    val colors = LocalWeiboColors.current
    val reduced = rememberReducedMotion()
    BackHandler(app.groupPickerOpen) { app.groupPickerOpen = false }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val listHeight = minOf(380.dp, (maxHeight * GROUP_SHEET_MAX_HEIGHT_RATIO).coerceAtLeast(160.dp))
        AnimatedVisibility(
            app.groupPickerOpen,
            enter = if (reduced) EnterTransition.None else fadeIn(),
            exit = if (reduced) ExitTransition.None else fadeOut(),
        ) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.42f)).clickable {
                    app.groupPickerOpen = false
                },
            )
        }
        AnimatedVisibility(
            app.groupPickerOpen,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter =
                if (reduced) {
                    EnterTransition.None
                } else {
                    slideInVertically(Motion.Standard.spec()) { it }
                },
            exit =
                if (reduced) {
                    ExitTransition.None
                } else {
                    slideOutVertically(Motion.Standard.spec()) { it }
                },
        ) {
            val drag = rememberSheetDrag { app.groupPickerOpen = false }
            Surface(
                Modifier
                    .graphicsLayer { translationY = drag.offset }
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .semantics { contentDescription = "信息流选择面板" }
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                color = colors.glassSheet,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                border = BorderStroke(0.75.dp, colors.glassBorder),
                shadowElevation = 14.dp,
            ) { GroupPickerContent(listHeight, drag) }
        }
    }
}

private const val SYSTEM_HEADER_OFFSET = 1
private const val CUSTOM_HEADER_OFFSET = 2

@Composable
private fun GroupPickerContent(
    maxHeight: Dp,
    drag: SheetDrag,
) {
    val app = LocalAppWorkspace.current
    val scope = rememberSourceScope(app)
    LaunchedEffect(app) { app.loadGroups() }
    val systemGroups: List<FeedGroup?> = listOf(null) + app.groups.filterNot(FeedGroup::isCustom)
    val customGroups: List<FeedGroup> = app.groups.filter(FeedGroup::isCustom)
    val selectedItemIndex =
        run {
            val sysIdx = systemGroups.indexOfFirst { it?.id == app.selectedGroupId }
            if (sysIdx >= 0) {
                if (sysIdx == 0) 0 else SYSTEM_HEADER_OFFSET + sysIdx
            } else {
                val customIdx = customGroups.indexOfFirst { it.id == app.selectedGroupId }
                if (customIdx >= 0) CUSTOM_HEADER_OFFSET + systemGroups.size + customIdx else 0
            }
        }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = selectedItemIndex)
    LaunchedEffect(systemGroups, customGroups, selectedItemIndex) { list.scrollToItem(selectedItemIndex) }
    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
        Column(Modifier.sheetHeader(drag)) {
            WeiboSheetDragHandle()
            GroupPickerHeader(
                onManage = {
                    app.groupPickerOpen = false
                    app.navigate(AppPage.GroupManager)
                },
                onClose = { app.groupPickerOpen = false },
            )
        }
        WeiboHairlineDivider(Modifier.padding(horizontal = WeiboSpacing.large))
        GroupPickerList(
            systemGroups = systemGroups,
            customGroups = customGroups,
            listState = list,
            drag = drag,
            maxHeight = maxHeight,
            onRefresh = { scope.launch { app.refreshGroups() } },
        )
    }
}

@Composable
private fun GroupPickerHeader(
    onManage: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = WeiboSpacing.large, end = WeiboSpacing.small, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            FEED_SCOPE_ACTION,
            Modifier.weight(1f),
            style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
        )
        Box(
            Modifier
                .heightIn(min = WeiboSpacing.minTouchTarget)
                .clickable(role = Role.Button, onClick = onManage)
                .semantics { contentDescription = "管理分组" },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "管理分组",
                modifier =
                    Modifier
                        .clip(CircleShape)
                        .background(colors.accentSurface)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.accent,
            )
        }
        SocialIconButton(SocialGlyph.Close, onClose, label = "关闭分组列表")
    }
}

@Composable
private fun GroupPickerList(
    systemGroups: List<FeedGroup?>,
    customGroups: List<FeedGroup>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    drag: SheetDrag,
    maxHeight: Dp,
    onRefresh: () -> Unit,
) {
    val app = LocalAppWorkspace.current
    LazyColumn(
        Modifier
            .sheetList(drag, listState)
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .padding(WeiboSpacing.small),
        state = listState,
    ) {
        item(key = "section-system", contentType = "section-header") {
            GroupSectionLabel("系统分组")
        }
        items(systemGroups, key = { it?.id ?: HOME_FEED }, contentType = { "friend-group" }) { group ->
            GroupPickerRow(
                title = group?.name ?: ALL_FOLLOWED_LABEL,
                selected = group?.id == app.selectedGroupId,
            ) {
                app.selectGroup(group?.id)
                app.groupPickerOpen = false
            }
        }
        if (customGroups.isNotEmpty()) {
            item(key = "section-custom", contentType = "section-header") {
                GroupSectionLabel("我的分组")
            }
            items(customGroups, key = { "custom:${it.id}" }, contentType = { "friend-group" }) { group ->
                GroupPickerRow(
                    title = group.name,
                    selected = group.id == app.selectedGroupId,
                ) {
                    app.selectGroup(group.id)
                    app.groupPickerOpen = false
                }
            }
        }
        when {
            !app.loadedGroups || app.groupLoading ->
                item(key = "loading", contentType = "feedback") {
                    WeiboLoadingSkeleton(label = "正在加载分组")
                }
            app.groupError != null ->
                item(key = "error", contentType = "feedback") {
                    WeiboErrorState(app.groupError.orEmpty(), onRefresh)
                }
            app.groups.isEmpty() ->
                item(key = "empty", contentType = "feedback") {
                    WeiboEmptyState("没有可显示的分组")
                }
        }
    }
}

@Composable
private fun GroupSectionLabel(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        style = WeiboTypography.caption.copy(fontWeight = FontWeight.SemiBold),
        color = LocalWeiboColors.current.textTertiary,
    )
}

@Composable
internal fun GroupPickerRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = WeiboSpacing.menuRow)
            .clip(RoundedCornerShape(WeiboRadius.control))
            .background(if (selected) colors.accentSurface else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            title,
            Modifier.weight(1f),
            style =
                WeiboTypography.bodyPrimary.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
            color = if (selected) colors.accent else colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected) SocialIcon(SocialGlyph.Check, colors.accent, Modifier.size(18.dp))
    }
}
