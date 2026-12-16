package com.weiboreopen.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.compose.DraftBoxActions
import com.weiboreopen.app.ui.compose.DraftBoxScreen
import com.weiboreopen.app.ui.profile.GroupManageScreen
import com.weiboreopen.app.ui.profile.RelationListScreen
import com.weiboreopen.app.ui.settings.AccountManageScreen
import com.weiboreopen.app.ui.settings.BrowseHistoryContent
import com.weiboreopen.app.ui.settings.BrowseHistoryFallbackCard
import com.weiboreopen.app.ui.settings.SettingsTopBar
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@Composable
internal fun SecondaryPaneSurface(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(LocalWeiboColors.current.background)) {
        content()
    }
}

@Composable
internal fun SecondaryLoadMore(
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val colors = LocalWeiboColors.current
    Box(
        Modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.large, vertical = WeiboSpacing.small),
        contentAlignment = Alignment.Center,
    ) {
        FilledTonalButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.heightIn(min = WeiboSpacing.minTouchTarget),
            shape = RoundedCornerShape(WeiboRadius.capsule),
            colors =
                ButtonDefaults.filledTonalButtonColors(
                    containerColor = colors.surfaceElevated,
                    contentColor = colors.textPrimary,
                    disabledContainerColor = colors.surface,
                    disabledContentColor = colors.textTertiary,
                ),
        ) {
            Text("加载更多", style = WeiboTypography.labelMedium)
        }
    }
}

@Composable
internal fun <T> LocalListContent(
    source: Flow<List<T>>,
    title: String,
    back: () -> Unit,
    content: @Composable (List<T>) -> Unit,
) {
    val rows = key(source) { source.collectAsState(initial = null).value }
    if (rows != null) {
        content(rows)
        return
    }
    SecondaryPaneSurface {
        Column(Modifier.fillMaxSize()) {
            SettingsTopBar(title, back)
            WeiboLoadingSkeleton(label = "正在读取$title")
        }
    }
}

@Composable
internal fun DraftBoxPane(
    back: () -> Unit,
    activeDraftId: String? = null,
    onChoose: ((com.weiboreopen.core.DraftPost?) -> Unit)? = null,
) {
    val app = LocalAppWorkspace.current
    val scope = app.source.scope
    val choose: (com.weiboreopen.core.DraftPost?) -> Unit =
        onChoose ?: { draft ->
            back()
            if (draft == null) {
                app.source.editor.openNewPost()
            } else {
                app.source.scope.launch { app.source.editor.openDraft(draft.id) }
            }
        }
    LocalListContent(app.draftsFlow, "草稿箱", back) { drafts ->
        SecondaryPaneSurface {
            DraftBoxScreen(
                drafts = drafts,
                activeDraftId = activeDraftId,
                actions =
                    DraftBoxActions(
                        onBack = back,
                        onRestoreDraft = { if (it.id == activeDraftId) back() else choose(it) },
                        onNewPost = { choose(null) },
                        onDeleteDraft = { id ->
                            if (id != activeDraftId) scope.launch { app.source.editor.deleteSavedDrafts(setOf(id)) }
                        },
                        onClearAll =
                            if (activeDraftId != null) {
                                null
                            } else {
                                { confirmedIds ->
                                    scope.launch {
                                        app.source.editor.deleteSavedDrafts(confirmedIds)
                                        app.notice("已删除所选草稿")
                                    }
                                }
                            },
                    ),
            )
        }
    }
}

@Composable
internal fun BrowseHistoryPane(back: () -> Unit) {
    val app = LocalAppWorkspace.current
    val scope = rememberSourceScope(app)
    LocalListContent(app.browseHistoryFlow, "浏览历史", back) { items ->
        val statuses = remember(items) { items.map { it.status } }
        val cards = rememberPreparedCards(statuses)
        val cardById = remember(cards) { cards.associateBy { it.post.id } }
        BrowseHistoryContent(
            items = items,
            onDeleteItem = { id -> scope.launch { app.repository.deleteBrowseHistory(id) } },
            onClearAll = {
                scope.launch {
                    app.repository.clearBrowseHistory()
                    app.notice("浏览历史已清空")
                }
            },
            onBack = back,
        ) { item, header ->
            val prepared = cardById[item.status.id]
            if (prepared != null) {
                AppStatusCard(prepared, header = header)
            } else {
                BrowseHistoryFallbackCard(item.status, { app.navigate(AppPage.Detail(item.status)) }, header)
            }
        }
    }
}

@Composable
internal fun RelationsPane(
    uid: String,
    followers: Boolean,
    back: () -> Unit,
) {
    val app = LocalAppWorkspace.current
    val route = AppPage.Relations(uid, followers)
    val owner = remember(app, route) { app.relationLists.getOrPut(route) { RelationListOwner(app, route) } }
    LaunchedEffect(owner) { owner.ensureLoaded() }

    RelationListScreen(
        title = if (followers) "粉丝列表" else "关注列表",
        users = owner.users,
        loading = owner.loading,
        error = owner.error,
        hasMore = owner.nextPage != null,
        position = owner.position,
        onUserClick = { targetUid -> app.navigate(AppPage.Profile(targetUid)) },
        onToggleFollow = owner::toggleFollow,
        onLoadMore = owner::loadNext,
        onRetry = owner::loadNext,
        onBack = back,
        refreshRequired = owner.refreshRequired,
        onRefresh = owner::refresh,
    )
}

@Composable
internal fun GroupManagePane(back: () -> Unit) {
    val app = LocalAppWorkspace.current
    val scope = rememberSourceScope(app)
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(app) { app.loadGroups() }

    fun mutate(
        success: String,
        failure: String,
        operation: suspend () -> Boolean,
    ) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (operation()) {
                    app.refreshGroups()
                    app.notice(success)
                } else {
                    app.notice(failure)
                }
            } finally {
                busy = false
            }
        }
    }
    GroupManageScreen(
        state =
            com.weiboreopen.app.ui.profile.GroupManageState(
                groups = app.managementGroups,
                layout = app.groupLayout,
                loading = busy || !app.loadedGroups || app.groupLoading,
                error = app.groupError,
                confirmedCreatedIds = app.confirmedCreatedGroupIds,
            ),
        actions =
            com.weiboreopen.app.ui.profile.GroupManageActions(
                create = { name ->
                    mutate(
                        "已创建分组",
                        "创建分组失败，请重试",
                    ) { app.createConfirmedGroup(name.trim()) }
                },
                rename = { id, name ->
                    mutate("分组名称已更新", "重命名失败，请重试") { app.renamePermittedGroup(id, name.trim()) }
                },
                delete = { id ->
                    mutate("已删除分组", "删除分组失败，请重试") { app.deletePermittedGroup(id) }
                },
                setLayout = app::updateGroupLayout,
                back = back,
                retry = { scope.launch { app.refreshGroups() } },
            ),
    )
}

internal suspend fun AppWorkspace.renamePermittedGroup(
    id: String,
    name: String,
): Boolean =
    managementGroups.any { it.id == id && it.canRename == true } && repository.renameFriendGroup(id, name).success

internal suspend fun AppWorkspace.deletePermittedGroup(id: String): Boolean {
    val deleted =
        managementGroups.any { it.id == id && it.canDelete == true } &&
            repository.deleteFriendGroup(id).success
    if (deleted) forgetCreatedGroup(id)
    return deleted
}

@Composable
internal fun AccountManagePane(
    state: M0State,
    navigate: (AppPage) -> Unit,
    back: () -> Unit,
) {
    val app = LocalAppWorkspace.current
    AccountManageScreen(
        accounts = state.accounts,
        onSwitchAccount = { id ->
            app.model.switchAccount(id)
            app.notice("正在切换账号…")
            back()
        },
        onAddAccount = { navigate(AppPage.Login(addAccount = true)) },
        onRemoveAccount = { id ->
            app.model.removeAccount(id)
        },
        onRevalidateCurrent = { navigate(AppPage.Login(addAccount = false)) },
        onBack = back,
        onSignOutAll = { app.model.signOut() },
    )
}
