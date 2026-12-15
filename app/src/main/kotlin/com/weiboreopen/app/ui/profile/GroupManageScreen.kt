package com.weiboreopen.app.ui.profile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.weiboreopen.app.GroupLayout
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.ParallaxSwipeBackContainer
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.app.ui.settings.SettingsSection
import com.weiboreopen.app.ui.settings.SettingsTopBar
import com.weiboreopen.app.ui.settings.WeiboSwitch
import com.weiboreopen.core.FeedGroup

internal fun manageableGroups(groups: List<FeedGroup>): List<FeedGroup> =
    groups.filter { it.isCustom && it.id.isNotBlank() && it.name.isNotBlank() }.distinctBy { it.id }

internal data class GroupManageActions(
    val create: (String) -> Unit,
    val rename: (String, String) -> Unit,
    val delete: (String) -> Unit,
    val setLayout: (GroupLayout) -> Unit,
    val back: () -> Unit,
    val retry: () -> Unit = {},
)

internal data class GroupManageState(
    val groups: List<FeedGroup>,
    val layout: GroupLayout,
    val loading: Boolean,
    val error: String?,
    val confirmedCreatedIds: Set<String>,
)

@Composable
internal fun GroupManageScreen(
    state: GroupManageState,
    actions: GroupManageActions,
    modifier: Modifier = Modifier,
) {
    val editable = manageableGroups(state.groups)
    val editor = remember { GroupOrderEditor(editable.map(FeedGroup::id)) }
    var create by rememberSaveable { mutableStateOf(false) }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmOrder by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(editable.map(FeedGroup::id)) { editor.reconcile(editable.map(FeedGroup::id)) }
    ParallaxSwipeBackContainer(
        onBack = actions.back,
        modifier = modifier,
        canDismiss = {
            if (editor.dirty) confirmOrder = true
            !editor.dirty
        },
    ) { requestBack ->
        WeiboAdaptiveContainer(Modifier.fillMaxSize().background(LocalWeiboColors.current.background)) {
            Column(Modifier.fillMaxSize()) {
                GroupManageHeader(requestBack, { create = true }, !state.loading && state.error == null)
                GroupManagementList(
                    state,
                    editor,
                    GroupListActions(actions.setLayout, { renameId = it }, { deleteId = it }, actions.retry),
                )
            }
        }
    }
    if (create) {
        GroupNameDialog("新建分组", "", { create = false }) {
            create = false
            actions.create(it)
        }
    }
    editable.firstOrNull { it.id == renameId && it.canRename == true }?.let { group ->
        GroupNameDialog("编辑分组", group.name, { renameId = null }) {
            renameId = null
            actions.rename(group.id, it)
        }
    }
    editable.firstOrNull { it.id == deleteId && it.canDelete == true }?.let { group ->
        DeleteGroupDialog(group, { deleteId = null }) {
            deleteId = null
            actions.delete(group.id)
        }
    }
    if (confirmOrder) {
        GroupOrderDialog(state.layout, editor, actions) { confirmOrder = false }
    }
}

@Composable
private fun GroupOrderDialog(
    layout: GroupLayout,
    editor: GroupOrderEditor,
    actions: GroupManageActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    val finish = {
        onDismiss()
        actions.back()
    }
    val save = {
        actions.setLayout(layout.reorder(editor.ids))
        finish()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text("保存分组顺序？") },
        text = { Text("顺序仅在本客户端生效。") },
        confirmButton = { WeiboButton("保存", save) },
        dismissButton = { WeiboButton("不保存", finish, variant = WeiboButtonVariant.Ghost) },
    )
}

@Composable
private fun GroupManageHeader(
    back: () -> Unit,
    create: () -> Unit,
    enabled: Boolean,
) {
    SettingsTopBar("分组管理", back) {
        SocialIconButton(SocialGlyph.Add, create, label = "新建分组", enabled = enabled)
    }
}

private data class GroupListActions(
    val setLayout: (GroupLayout) -> Unit,
    val rename: (String) -> Unit,
    val delete: (String) -> Unit,
    val retry: () -> Unit,
)

@Composable
private fun GroupManagementList(
    state: GroupManageState,
    editor: GroupOrderEditor,
    actions: GroupListActions,
) {
    val list = rememberLazyListState()
    val colors = LocalWeiboColors.current
    val reduced = rememberReducedMotion()
    val byId = manageableGroups(state.groups).associateBy(FeedGroup::id)
    val ordered = editor.ids.mapNotNull(byId::get)
    LaunchedEffect(editor.draggingId, editor.ids) {
        val id = editor.draggingId ?: return@LaunchedEffect
        val index = editor.ids.indexOf(id) + 2
        val visible = list.layoutInfo.visibleItemsInfo.map { it.index }
        if (visible.isNotEmpty() && index !in visible) list.scrollToItem(index)
    }
    LazyColumn(Modifier.fillMaxSize(), state = list) {
        item(key = "system-groups", contentType = "system-group-panel") {
            SystemGroupPanel(state.groups.filterNot(FeedGroup::isCustom), state.layout, actions.setLayout)
        }
        item(key = "custom-heading", contentType = "heading") {
            Text(
                "分组 · 本机拖动排序",
                Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp).semantics { heading() },
                style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textSecondary,
            )
        }
        items(ordered, key = { "group:${it.id}" }, contentType = { "group" }) { group ->
            val placement = if (reduced || editor.draggingId == group.id) Modifier else Modifier.animateItem()
            CustomGroupRow(
                group,
                editor,
                !state.loading,
                actions,
                confirmedCreated = group.id in state.confirmedCreatedIds,
                modifier = placement,
            )
        }
        if (state.loading) {
            item(key = "loading", contentType = "feedback") { WeiboLoadingSkeleton(label = "正在加载分组") }
        }
        if (!state.loading && state.error != null) {
            item(key = "error", contentType = "feedback") { WeiboErrorState(state.error, actions.retry) }
        }
        if (!state.loading && state.error == null && ordered.isEmpty()) {
            item(key = "empty", contentType = "feedback") { WeiboEmptyState("还没有可排序的分组") }
        }
    }
}

@Composable
private fun SystemGroupPanel(
    groups: List<FeedGroup>,
    layout: GroupLayout,
    onLayout: (GroupLayout) -> Unit,
) {
    val colors = LocalWeiboColors.current
    SettingsSection("首页显示 · 仅本机") {
        Text(
            "全部关注",
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            style = WeiboTypography.bodyPrimary,
            color = colors.textPrimary,
        )
        groups.forEach { group ->
            val checked = group.id !in layout.hiddenSystemIds
            WeiboHairlineDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .toggleable(checked, role = Role.Switch, onValueChange = {
                        onLayout(layout.setSystemVisible(group.id, it))
                    }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(group.name, Modifier.weight(1f), style = WeiboTypography.bodyPrimary, color = colors.textPrimary)
                WeiboSwitch(checked, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun CustomGroupRow(
    group: FeedGroup,
    editor: GroupOrderEditor,
    enabled: Boolean,
    actions: GroupListActions,
    confirmedCreated: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    var rowHeight by remember { mutableIntStateOf(0) }
    val active = editor.draggingId == group.id
    val shape = RoundedCornerShape(WeiboRadius.control)
    Column(
        modifier
            .fillMaxWidth()
            .onSizeChanged { rowHeight = it.height }
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .zIndex(if (active) 1f else 0f)
            .graphicsLayer { translationY = if (active) editor.offsetPx else 0f }
            .background(if (active) colors.accentSurface else colors.surface, shape)
            .then(if (active) Modifier.border(1.5.dp, colors.accent, shape) else Modifier),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            GroupDragHandle(group, editor, rowHeight, enabled)
            GroupRowName(group.name, confirmedCreated, Modifier.weight(1f))
            if (group.canRename == true) {
                SocialIconButton(
                    SocialGlyph.Edit,
                    { actions.rename(group.id) },
                    label = "编辑${group.name}",
                    enabled = enabled,
                )
            }
            if (group.canDelete == true) {
                SocialIconButton(
                    SocialGlyph.Trash,
                    { actions.delete(group.id) },
                    label = "删除${group.name}",
                    enabled = enabled,
                    tint = colors.danger,
                )
            }
            if (group.canRename != true && group.canDelete != true) {
                Text(
                    if (group.canRename == false && group.canDelete == false) "只读" else "管理权限未确认",
                    style = WeiboTypography.caption,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun GroupRowName(
    name: String,
    confirmedCreated: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Column(modifier) {
        Text(
            name,
            style = WeiboTypography.bodyPrimary,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (confirmedCreated) {
            Text("本机创建记录", style = WeiboTypography.caption, color = colors.textSecondary)
        }
    }
}

@Composable
private fun GroupDragHandle(
    group: FeedGroup,
    editor: GroupOrderEditor,
    height: Int,
    enabled: Boolean,
) {
    val colors = LocalWeiboColors.current
    val drag =
        if (enabled) {
            Modifier.pointerInput(group.id, height) {
                detectDragGestures(
                    onDragStart = { editor.start(group.id) },
                    onDragEnd = editor::end,
                    onDragCancel = editor::end,
                    onDrag = { change, delta ->
                        change.consume()
                        editor.drag(delta.y, height.toFloat())
                    },
                )
            }
        } else {
            Modifier
        }
    Box(
        Modifier.size(48.dp).then(drag).semantics {
            contentDescription = "调整${group.name}顺序"
            customActions =
                if (enabled) {
                    listOf(
                        CustomAccessibilityAction("上移") {
                            editor.move(group.id, -1)
                        },
                        CustomAccessibilityAction("下移") { editor.move(group.id, 1) },
                    )
                } else {
                    emptyList()
                }
        },
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (enabled) colors.textSecondary else colors.textTertiary
        Canvas(Modifier.size(20.dp)) {
            val pitch = 4.dp.toPx()
            val radius = 1.1.dp.toPx()
            for (row in -1..1) {
                drawCircle(tint, radius, center + Offset(-pitch / 2, row * pitch))
                drawCircle(tint, radius, center + Offset(pitch / 2, row * pitch))
            }
        }
    }
}

@Composable
internal fun GroupNameDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by rememberSaveable(initial) { mutableStateOf(initial) }
    val colors = LocalWeiboColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("保存将向微博提交当前账号的分组变更。")
                OutlinedTextField(
                    name,
                    { name = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("分组名称") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            WeiboButton("保存", { onSave(name.trim()) }, enabled = name.isNotBlank() && name.trim() != initial)
        },
        dismissButton = { WeiboButton("取消", onDismiss, variant = WeiboButtonVariant.Ghost) },
    )
}

@Composable
private fun DeleteGroupDialog(
    group: FeedGroup,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
) {
    WeiboDestructiveDialog(
        "删除分组？",
        "将向微博提交删除当前账号分组「${group.name}」的请求。",
        "删除",
        onDismiss,
        onDelete,
    )
}
