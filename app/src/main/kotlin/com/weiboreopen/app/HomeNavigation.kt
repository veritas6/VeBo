package com.weiboreopen.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.MagneticSegmentedControl
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.ui.components.AuthorAvatar
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.app.ui.components.VerifiedBadge
import com.weiboreopen.core.Author
import com.weiboreopen.core.UserProfile
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.delay

private const val DRAWER_WIDTH_FRACTION = 0.80f
private const val FAB_STAGGER_MS = 35L
private const val DOCK_SHADOW_DP = 10f

private const val DOCK_HIDDEN_SCALE = 0.94f
private const val FAB_HIDDEN_SCALE = 0.86f

internal enum class DockLayer(
    private val hiddenScale: Float,
    val travel: Dp,
) {
    Pill(DOCK_HIDDEN_SCALE, 20.dp),
    Fab(FAB_HIDDEN_SCALE, 22.dp),
    ;

    fun scale(progress: Float) = hiddenScale + (1f - hiddenScale) * progress
}

internal fun dockShadowDp(progress: Float) = DOCK_SHADOW_DP * progress.coerceIn(0f, 1f)

internal fun fabPressScale(
    pressed: Boolean,
    reduced: Boolean,
) = if (pressed && !reduced) Motion.PRESSED_SCALE else Motion.RESTING_SCALE

private const val DOCK_VISIBILITY_EPSILON = 0.01f
internal val primaryTabs = listOf(HomeTab.Feed, HomeTab.Messages, HomeTab.Discover)

internal fun visiblePrimaryTabs(hideHotTab: Boolean) = if (hideHotTab) primaryTabs.dropLast(1) else primaryTabs

internal val HomeDockPadding = 88.dp
internal val LocalHomeDockPadding = androidx.compose.runtime.staticCompositionLocalOf { 0.dp }

@Composable
internal fun FloatingNavigation(
    tab: HomeTab,
    unreadTotal: Int,
    navigate: (HomeTab) -> Unit,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    composeEnabled: Boolean = false,
) {
    val app = LocalAppWorkspace.current
    val reduced = rememberReducedMotion()
    val prefs by app.model.readerPreferences.collectAsState()
    val tabs = visiblePrimaryTabs(prefs.hideHotTab)
    val dockVisible = visible || prefs.keepDockVisible
    val showCompose = tab == HomeTab.Feed && composeEnabled && !prefs.hideComposeButton
    val fabScrollVisible = rememberFabScrollVisible(dockVisible, reduced)
    val dockProgress =
        animateFloatAsState(
            targetValue = if (dockVisible) 1f else 0f,
            animationSpec = Motion.springOrSnap(Motion.Snappy, reduced),
            label = "DockVisibility",
        )
    val fabVisible = fabScrollVisible && showCompose
    val fabProgress =
        animateFloatAsState(
            targetValue = if (fabVisible) 1f else 0f,
            animationSpec = Motion.springOrSnap(Motion.Snappy, reduced),
            label = "FabVisibility",
        )
    val pillMounted by remember { derivedStateOf { dockProgress.value > DOCK_VISIBILITY_EPSILON } }
    val fabMounted by remember { derivedStateOf { fabProgress.value > DOCK_VISIBILITY_EPSILON } }
    if (pillMounted || fabMounted) {
        FloatingDockLayout(tabs.size, prefs.fabOnLeft, modifier) {
            FloatingDockPill(tabs, tab, unreadTotal, dockVisible && pillMounted, dockProgress, navigate)
            if (showCompose || fabMounted) {
                ComposeDockButton(
                    enabled = dockVisible && fabVisible && fabMounted,
                    progress = fabProgress,
                )
            }
        }
    }
}

@Composable
internal fun rememberFabScrollVisible(
    dockVisible: Boolean,
    reduced: Boolean,
): Boolean {
    var visible by remember { mutableStateOf(dockVisible) }
    LaunchedEffect(dockVisible, reduced) {
        if (!reduced) delay(FAB_STAGGER_MS)
        visible = dockVisible
    }
    return visible
}

@Composable
private fun FloatingDockPill(
    tabs: List<HomeTab>,
    selectedTab: HomeTab,
    unreadTotal: Int,
    dockVisible: Boolean,
    dockProgress: State<Float>,
    navigate: (HomeTab) -> Unit,
) {
    val colors = LocalWeiboColors.current
    Surface(
        modifier = Modifier.dockScaleLayer(dockProgress, DockLayer.Pill),
        shape = CircleShape,
        color = colors.glassSurface,
        border = BorderStroke(0.75.dp, colors.glassBorder),
    ) {
        Box(
            Modifier.background(
                Brush.verticalGradient(listOf(colors.glassSheenTop, Color.Transparent)),
            ),
        ) {
            MagneticSegmentedControl(
                labels = tabs.map { it.label },
                selectedIndex = tabs.indexOf(selectedTab),
                onSelect = { index: Int -> navigate(tabs[index]) }.takeIf { dockVisible },
                dockContent = { index, selected -> DockTabLabel(tabs[index], selected, unreadTotal) },
            )
        }
    }
}

private fun Modifier.dockScaleLayer(
    progress: State<Float>,
    layer: DockLayer,
    press: State<Float>? = null,
): Modifier =
    graphicsLayer {
        val p = progress.value.coerceIn(0f, 1f)
        alpha = p
        val scale = layer.scale(p) * (press?.value ?: 1f)
        scaleX = scale
        scaleY = scale
        translationY = (1f - p) * layer.travel.toPx()
        shape = CircleShape
        shadowElevation = dockShadowDp(p).dp.toPx()
    }

@Composable
private fun FloatingDockLayout(
    tabCount: Int,
    composeOnLeft: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier.fillMaxWidth().padding(vertical = 8.dp)) { children, constraints ->
        val width = constraints.maxWidth
        val edge = 12.dp.roundToPx()
        val dockMax = if (tabCount == 2) 136.dp.roundToPx() else 192.dp.roundToPx()
        val button = children.getOrNull(1)?.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val dockMin = tabCount * WeiboSpacing.minTouchTarget.roundToPx() + 2 * WeiboSpacing.xSmall.roundToPx()
        val span = (width - 2 * (button?.width ?: 0)).coerceAtLeast(0)
        val gap = minOf(8.dp.roundToPx(), ((span - dockMin) / 2).coerceAtLeast(0))
        val dockWidth =
            if (button == null) {
                minOf(dockMax, (width - 2 * edge).coerceAtLeast(0))
            } else {
                minOf(dockMax, span - 2 * gap, maxOf(dockMin, span - 2 * (gap + edge)))
            }
        val dock = children[0].measure(constraints.copy(minWidth = dockWidth, maxWidth = dockWidth, minHeight = 0))
        val height = constraints.constrainHeight(maxOf(dock.height, button?.height ?: 0))
        layout(width, height) {
            val dockLeft = (width - dock.width) / 2
            dock.place(dockLeft, (height - dock.height) / 2)
            if (button != null) {
                val x = if (composeOnLeft) dockLeft - gap - button.width else dockLeft + dock.width + gap
                button.place(x, (height - button.height) / 2)
            }
        }
    }
}

@Composable
private fun DockTabLabel(
    tab: HomeTab,
    selected: Boolean,
    unreadTotal: Int,
) {
    val colors = LocalWeiboColors.current
    val tint = if (selected) colors.accent else colors.textSecondary
    val unread = tab == HomeTab.Messages && unreadTotal > 0
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    ) {
        Text(
            tab.label,
            style =
                WeiboTypography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    lineHeight = WeiboTypography.labelMedium.fontSize,
                ),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (unread) DockUnreadDot(unreadTotal)
    }
}

@Composable
private fun DockUnreadDot(
    unreadTotal: Int,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(6.dp)
            .background(LocalWeiboColors.current.likeActive, CircleShape)
            .semantics { contentDescription = "未读消息 $unreadTotal 条" },
    )
}

@Composable
private fun ComposeDockButton(
    enabled: Boolean,
    progress: State<Float>,
    modifier: Modifier = Modifier,
) {
    val app = LocalAppWorkspace.current
    val colors = LocalWeiboColors.current
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val reduced = rememberReducedMotion()
    val press =
        animateFloatAsState(
            fabPressScale(pressed && enabled, reduced),
            Motion.springOrSnap(Motion.Snappy, reduced),
            label = "Compose press",
        )
    Surface(
        modifier.size(52.dp).dockScaleLayer(progress, DockLayer.Fab, press),
        shape = CircleShape,
        color = colors.accent.copy(alpha = 0.96f),
        border = BorderStroke(0.75.dp, Color.White.copy(alpha = if (colors.isDark) 0.22f else 0.34f)),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .combinedClickable(
                    interactionSource = interactions,
                    indication = LocalIndication.current,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = app.source.editor::openNewPost,
                    onLongClick = { app.groupPickerOpen = true },
                    onLongClickLabel = FEED_SCOPE_ACTION,
                    hapticFeedbackEnabled = LocalReaderStyle.current.mediaReading.hapticsEnabled,
                ).semantics { contentDescription = "写微博" },
            contentAlignment = Alignment.Center,
        ) {
            SocialIcon(SocialGlyph.Add, colors.onAccent, Modifier.size(22.dp))
        }
    }
}

@Composable
internal fun HomeHeader(
    title: String,
    modifier: Modifier = Modifier,
    onTitleClick: (() -> Unit)? = null,
    titleClickLabel: String? = null,
    actions: @Composable () -> Unit = {},
) {
    val app = LocalAppWorkspace.current
    val colors = LocalWeiboColors.current
    Column(modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SocialIconButton(SocialGlyph.Menu, { app.drawerOpen = true }, tint = colors.textPrimary)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                val click =
                    onTitleClick?.let {
                        Modifier.clickable(onClickLabel = titleClickLabel, onClick = it)
                    } ?: Modifier
                Box(click.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    Text(
                        title,
                        style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            actions()
        }
        WeiboHairlineDivider()
    }
}

@Composable
internal fun HomePanels(onTab: (HomeTab) -> Unit) {
    Box(Modifier.fillMaxSize()) {
        HomeDrawer(onTab)
        AccountSwitcherSheet()
        FriendGroupPicker()
    }
}

@Composable
internal fun HomeDrawer(
    onTab: (HomeTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val app = LocalAppWorkspace.current
    val colors = LocalWeiboColors.current
    val reduced = rememberReducedMotion()
    BackHandler(app.drawerOpen && !app.accountSwitcherOpen) { app.drawerOpen = false }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val drawerWidth = minOf(maxWidth * DRAWER_WIDTH_FRACTION, 316.dp)
        AnimatedVisibility(
            visible = app.drawerOpen,
            enter = if (reduced) EnterTransition.None else fadeIn(),
            exit = if (reduced) ExitTransition.None else fadeOut(),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.36f))
                    .semantics { contentDescription = "关闭侧栏" }
                    .clickable(role = Role.Button) { app.drawerOpen = false },
            )
        }
        AnimatedVisibility(
            visible = app.drawerOpen,
            modifier = Modifier.align(Alignment.CenterStart),
            enter = if (reduced) EnterTransition.None else slideInHorizontally(Motion.Standard.spec()) { -it },
            exit = if (reduced) ExitTransition.None else slideOutHorizontally(Motion.Standard.spec()) { -it },
        ) {
            Surface(
                Modifier
                    .width(drawerWidth)
                    .fillMaxHeight()
                    // Participate in hit testing over blank areas without consuming child gestures.
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                color = colors.surface,
                shadowElevation = 12.dp,
            ) {
                DrawerContent(onTab)
            }
        }
    }
}

@Composable
private fun DrawerContent(onTab: (HomeTab) -> Unit) {
    val app = LocalAppWorkspace.current
    val colors = LocalWeiboColors.current
    Column(Modifier.fillMaxHeight().navigationBarsPadding()) {
        DrawerAccountHeader(
            onProfile = {
                app.drawerOpen = false
                onTab(HomeTab.Profile)
            },
            onOpenAccountSwitcher = { app.accountSwitcherOpen = true },
            onOpenRelations = { uid, followers ->
                app.drawerOpen = false
                app.navigate(AppPage.Relations(uid, followers = followers))
            },
        )
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(top = 6.dp, bottom = WeiboSpacing.small),
        ) {
            DrawerItem("个人资料", SocialGlyph.User) {
                app.drawerOpen = false
                onTab(HomeTab.Profile)
            }
            DrawerItem("收藏/赞/评论", SocialGlyph.Bookmark) {
                app.drawerOpen = false
                app.navigate(AppPage.Saved)
            }
            DrawerItem("浏览历史", SocialGlyph.History) {
                app.drawerOpen = false
                app.navigate(AppPage.BrowseHistory)
            }
            DrawerItem("草稿箱", SocialGlyph.Edit) {
                app.drawerOpen = false
                app.navigate(AppPage.DraftBox)
            }
            WeiboHairlineDivider(Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
            DrawerItem("设置", SocialGlyph.Settings) {
                app.drawerOpen = false
                onTab(HomeTab.Settings)
            }
        }
        DrawerFooterBar(
            isDark = colors.isDark,
            onToggleTheme = {
                app.model.setAppearance(if (colors.isDark) Appearance.Light else Appearance.Dark)
            },
        )
    }
}

@Composable
private fun DrawerFooterBar(
    isDark: Boolean,
    onToggleTheme: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Column(Modifier.fillMaxWidth()) {
        WeiboHairlineDivider()
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SocialIconButton(
                glyph = if (isDark) SocialGlyph.Sun else SocialGlyph.Moon,
                onClick = onToggleTheme,
                label = if (isDark) "切换浅色模式" else "切换深色模式",
                tint = colors.textPrimary,
            )
        }
    }
}

@Composable
private fun DrawerAccountHeader(
    onProfile: () -> Unit,
    onOpenAccountSwitcher: () -> Unit,
    onOpenRelations: (uid: String, followers: Boolean) -> Unit,
) {
    val app = LocalAppWorkspace.current
    val state by app.model.state.collectAsState()
    LaunchedEffect(app, state.online, state.loggedIn, app.ownUid, app.drawerOpen) {
        if (!app.drawerOpen || app.drawerProfile != null) return@LaunchedEffect
        val targetUid =
            if (!state.online) {
                FIXTURE_PROFILE_UID
            } else if (state.loggedIn) {
                app.ownUid ?: (app.source.api.currentUserId() as? WeiboResult.Success)?.value
            } else {
                null
            }
        if (!targetUid.isNullOrBlank()) {
            val result = app.source.request { app.repository.userProfile(targetUid) }
            if (result is WeiboResult.Success) app.drawerProfile = result.value
        }
    }
    val account = state.accounts.firstOrNull { it.active }.takeIf { state.online }
    val profile = app.drawerProfile
    val name = profile?.name ?: account?.displayName ?: if (state.loggedIn) DEFAULT_ACCOUNT_FALLBACK else "尚未登录"
    val avatar = Author(profile?.id ?: account?.uid.orEmpty(), name, profile?.avatar ?: account?.avatarUrl)
    DrawerAccountHeaderBody(
        avatar = avatar,
        name = name,
        profile = profile,
        onProfile = onProfile,
        onOpenAccountSwitcher = onOpenAccountSwitcher,
        onOpenRelations = onOpenRelations,
    )
}

@Composable
private fun DrawerAccountHeaderBody(
    avatar: Author,
    name: String,
    profile: UserProfile?,
    onProfile: () -> Unit,
    onOpenAccountSwitcher: () -> Unit,
    onOpenRelations: (uid: String, followers: Boolean) -> Unit,
) {
    val colors = LocalWeiboColors.current
    val primaryText = colors.textPrimary
    val secondaryText = colors.textSecondary
    Column(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 24.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clickable(onClick = onProfile)) {
                AuthorAvatar(avatar, 44.dp)
            }
            Spacer(Modifier.weight(1f))
            SocialIconButton(
                SocialGlyph.MoreVertCircle,
                onOpenAccountSwitcher,
                label = "切换账号",
                tint = primaryText,
            )
        }
        Spacer(Modifier.height(10.dp))
        DrawerAccountIdentity(name, profile, primaryText, secondaryText, onProfile)
        if (profile != null) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                DrawerStatLink(profile.friendsCount.toString(), "正在关注", primaryText, secondaryText) {
                    onOpenRelations(profile.id, false)
                }
                DrawerStatLink(profile.followersCount.toString(), "关注者", primaryText, secondaryText) {
                    onOpenRelations(profile.id, true)
                }
            }
        }
    }
}

@Composable
private fun DrawerAccountIdentity(
    name: String,
    profile: UserProfile?,
    primaryText: Color,
    secondaryText: Color,
    onProfile: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(end = 12.dp)
            .clickable(onClick = onProfile),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                name,
                Modifier.weight(1f, fill = false),
                style = WeiboTypography.titleLarge,
                color = primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (profile?.verified == true) {
                VerifiedBadge(true, verificationType = profile.verificationType)
            }
        }
        val subtitle = profile?.verifiedReason?.takeIf(String::isNotBlank) ?: "查看个人主页"
        Text(
            subtitle,
            style = WeiboTypography.bodySecondary,
            color = secondaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DrawerStatLink(
    count: String,
    label: String,
    primaryText: Color,
    secondaryText: Color,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .heightIn(min = 32.dp)
            .clickable(role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            count,
            style = WeiboTypography.tabularLabel.copy(fontWeight = FontWeight.Bold),
            color = primaryText,
        )
        Text(label, style = WeiboTypography.caption, color = secondaryText)
    }
}

@Composable
private fun DrawerItem(
    label: String,
    glyph: SocialGlyph,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SocialIcon(glyph, colors.textPrimary, Modifier.size(22.dp))
        Text(
            label,
            color = colors.textPrimary,
            style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
