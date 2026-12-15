package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.BuildConfig
import com.weiboreopen.app.HomeHeader
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.ParallaxSwipeBackContainer
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier,
    inlineMuteRules: Boolean = false,
    onBack: (() -> Unit)? = null,
) {
    var page by rememberSaveable { mutableStateOf(if (inlineMuteRules) SettingsPage.Rules else SettingsPage.Overview) }
    var confirmation by rememberSaveable { mutableStateOf<SettingsConfirmation?>(null) }
    val overviewScroll = rememberLazyListState()
    val aboutScroll = rememberScrollState()
    val back = {
        page =
            when (page) {
                SettingsPage.Rules -> SettingsPage.Blocking
                SettingsPage.Storage -> SettingsPage.Media
                SettingsPage.UsageAndPrivacy -> SettingsPage.About
                else -> SettingsPage.Overview
            }
    }
    when (page) {
        SettingsPage.Overview ->
            SettingsOverview(state, onAction, { page = it }, overviewScroll, onBack, modifier)
        else ->
            key(page) {
                ParallaxSwipeBackContainer(onBack = back) { exit ->
                    when (page) {
                        SettingsPage.Rules -> MuteRulesScreen(state, onAction, exit, modifier)
                        SettingsPage.About ->
                            AboutSettings(
                                debugAvailable = state.showDebugProbeEntry,
                                back = exit,
                                onAction = onAction,
                                onOpenUsageAndPrivacy = { page = SettingsPage.UsageAndPrivacy },
                                scroll = aboutScroll,
                                modifier = modifier,
                            )
                        SettingsPage.UsageAndPrivacy -> UsageAndPrivacySettings(exit, onAction, modifier)
                        else ->
                            SettingsDetail(
                                page = page,
                                state = state,
                                onAction = onAction,
                                onBack = exit,
                                onOpenRules = { page = SettingsPage.Rules },
                                onOpenStorage = { page = SettingsPage.Storage },
                                onConfirm = { confirmation = it },
                                modifier = modifier,
                            )
                    }
                }
            }
    }
    confirmation?.let { action ->
        WeiboDestructiveDialog(action.title, action.description, action.label, { confirmation = null }, {
            confirmation = null
            onAction(action.action)
        })
    }
}

private enum class SettingsPage(
    val title: String,
) {
    Overview("设置"),
    Appearance("外观"),
    Reading("阅读与浏览"),
    Media("媒体与保存"),
    Storage("存储与缓存"),
    Privacy("隐私设置"),
    Messages("消息设置"),
    Blocking("屏蔽设置"),
    Rules("本机屏蔽规则"),
    About("关于与帮助"),
    UsageAndPrivacy("使用说明与隐私"),
}

@Suppress("LongParameterList") // Overview binds directory state, navigation, scroll, and top-bar back action.
@Composable
private fun SettingsOverview(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    onOpen: (SettingsPage) -> Unit,
    scroll: LazyListState,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(colors.background)) {
        Column(Modifier.fillMaxSize()) {
            if (onBack != null) SettingsTopBar("设置", onBack) else HomeHeader("设置")
            LazyColumn(
                Modifier.weight(1f),
                state = scroll,
                contentPadding = PaddingValues(bottom = WeiboSpacing.xLarge),
            ) {
                item(key = "personal", contentType = "directory") {
                    SettingsPersonalSection(state, onAction, onOpen)
                }
                item(key = "experience", contentType = "directory") {
                    SettingsExperienceSection(state, onOpen)
                }
                item(key = "data", contentType = "directory") {
                    SettingsDataSection(onOpen)
                }
                item(key = "version", contentType = "footer") {
                    Text(
                        BuildConfig.VERSION_NAME,
                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 12.dp),
                        style = WeiboTypography.tabularCaption,
                        color = colors.textTertiary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsPersonalSection(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    onOpen: (SettingsPage) -> Unit,
) {
    val blockingNote = "已拦截 ${state.adBlockedTotal} 条推广 · ${state.muteRules.count { it.enabled }} 条启用规则"
    SettingsSection("账号与安全") {
        AccountSettingsRows(state, onAction)
        WeiboHairlineDivider()
        SettingsDirectoryRow(
            SettingsPage.Privacy,
            "外链安全 · 隐私与痕量控制",
            SettingsRowIcon(SocialGlyph.Shield),
            onOpen,
        )
        WeiboHairlineDivider()
        SettingsDirectoryRow(
            SettingsPage.Messages,
            "未读角标 · 订阅号折叠 · 提醒",
            SettingsRowIcon(SocialGlyph.Bell),
            onOpen,
        )
        WeiboHairlineDivider()
        SettingsDirectoryRow(
            SettingsPage.Blocking,
            blockingNote,
            SettingsRowIcon(SocialGlyph.Block),
            onOpen,
        )
    }
}

@Composable
private fun SettingsExperienceSection(
    state: SettingsUiState,
    onOpen: (SettingsPage) -> Unit,
) {
    val themeLabel =
        when (state.themeMode) {
            ThemeMode.System -> "跟随系统"
            ThemeMode.Light -> "浅色"
            ThemeMode.Dark -> "深色"
        }
    SettingsSection("使用体验") {
        SettingsDirectoryRow(
            SettingsPage.Appearance,
            "$themeLabel · 头像/图标",
            SettingsRowIcon(SocialGlyph.Moon),
            onOpen,
        )
        WeiboHairlineDivider()
        SettingsDirectoryRow(
            SettingsPage.Reading,
            "逆序阅读 · 字体行距 · 浮岛与发博按钮",
            SettingsRowIcon(SocialGlyph.Home),
            onOpen,
        )
        WeiboHairlineDivider()
        SettingsDirectoryRow(
            SettingsPage.Media,
            "原图保存 · 视频手势 · 音效 · 存储与缓存",
            SettingsRowIcon(SocialGlyph.Photo),
            onOpen,
        )
    }
}

@Composable
private fun SettingsDataSection(onOpen: (SettingsPage) -> Unit) {
    SettingsSection("数据与帮助") {
        SettingsDirectoryRow(
            SettingsPage.About,
            "版本信息 · 使用说明与隐私契约",
            SettingsRowIcon(SocialGlyph.ExternalLink),
            onOpen,
        )
    }
}

@Composable
private fun SettingsDirectoryRow(
    page: SettingsPage,
    note: String?,
    icon: SettingsRowIcon,
    onOpen: (SettingsPage) -> Unit,
) {
    SettingsIconNavigationRow(page.title, note, icon, { onOpen(page) })
}

@Suppress("LongParameterList") // Settings detail host dispatches all preference sub-pages.
@Composable
private fun SettingsDetail(
    page: SettingsPage,
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    onBack: () -> Unit,
    onOpenRules: () -> Unit,
    onOpenStorage: () -> Unit,
    onConfirm: (SettingsConfirmation) -> Unit,
    modifier: Modifier = Modifier,
) {
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(LocalWeiboColors.current.background)) {
        Column(Modifier.fillMaxSize()) {
            SettingsTopBar(page.title, onBack)
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = WeiboSpacing.xLarge)) {
                when (page) {
                    SettingsPage.Appearance ->
                        item(key = "appearance", contentType = "preferences") { AppearanceSettings(state, onAction) }
                    SettingsPage.Privacy ->
                        item(key = "privacy", contentType = "preferences") {
                            PrivacySettings(state.readerPreferences, onAction)
                        }
                    SettingsPage.Messages ->
                        item(key = "messages", contentType = "preferences") {
                            MessageSettings(state.readerPreferences, onAction)
                        }
                    SettingsPage.Blocking ->
                        item(key = "blocking", contentType = "preferences") {
                            BlockingSettings(state, onAction, onOpenRules)
                        }
                    SettingsPage.Reading -> readingPreferenceItems(state, onAction)
                    SettingsPage.Media -> mediaPreferenceItems(state, onAction, onOpenStorage)
                    SettingsPage.Storage -> storageCacheItems(state, onConfirm)
                    else -> error("Not a settings detail page")
                }
            }
        }
    }
}

@Composable
private fun BlockingSettings(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    onOpenRules: () -> Unit,
) {
    SettingsSection("本机设置") {
        SettingsNavigationRow(
            "本机屏蔽规则",
            "已拦截 ${state.adBlockedTotal} 条推广 · ${state.muteRules.count { it.enabled }} 条启用规则",
            null,
            onOpenRules,
        )
    }
    SettingsSection("微博账号") {
        SettingsNavigationRow("账号屏蔽微博 · 官方帮助", "微博账号的屏蔽微博设置由微博管理", null, {
            onAction(SettingsAction.OpenBlockedPostsHelp)
        })
        WeiboHairlineDivider()
        SettingsNavigationRow("账号屏蔽用户 · 官方帮助", "账号黑名单由微博管理", null, {
            onAction(SettingsAction.OpenBlockingHelp)
        })
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.readingPreferenceItems(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
) {
    item(key = "reading", contentType = "preferences") { ReadingSettings(state, onAction) }
    item(key = "additional-reading", contentType = "preferences") {
        AdditionalReadingSettings(state.readerPreferences, onAction)
    }
    item(key = "feed-display", contentType = "preferences") {
        FeedDisplaySettings(state.readerPreferences.feedReading) { transform ->
            onAction(
                SettingsAction.UpdateReadingPreference { it.copy(feedReading = transform(it.feedReading)) },
            )
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.mediaPreferenceItems(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    onOpenStorage: () -> Unit,
) {
    item(key = "picture-preferences", contentType = "preferences") {
        PictureSettings(state.readerPreferences.mediaReading.pictures) { transform ->
            onAction(
                SettingsAction.UpdateMediaReadingPreferences { it.copy(pictures = transform(it.pictures)) },
            )
        }
    }
    item(key = "video-preferences", contentType = "preferences") {
        VideoPlaybackSettings(state.readerPreferences.mediaReading, {
            onAction(SettingsAction.UpdateMediaReadingPreferences(it))
        })
    }
    item(key = "media-loading", contentType = "preferences") {
        MediaLoadingSettings(state.readerPreferences.mediaReading, {
            onAction(SettingsAction.UpdateMediaReadingPreferences(it))
        })
    }
    item(key = "interaction-feedback", contentType = "preferences") {
        InteractionPreferenceSettings(state.readerPreferences.mediaReading, {
            onAction(SettingsAction.UpdateMediaReadingPreferences(it))
        })
    }
    item(key = "storage-entry", contentType = "preferences") {
        StorageEntrySection(state.displayCacheSize, onOpenStorage)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.storageCacheItems(
    state: SettingsUiState,
    onConfirm: (SettingsConfirmation) -> Unit,
) {
    item(key = "storage-usage", contentType = "storage") {
        StorageUsageSection(state.storageStats, state.displayCacheSize)
    }
    item(key = "storage-cleanup", contentType = "storage") {
        StorageCleanupSection(
            onClearImageCache = { onConfirm(SettingsConfirmation.ImageCache) },
            onClearAllCache = { onConfirm(SettingsConfirmation.Cache) },
        )
    }
}

@Composable
private fun AccountSettingsRows(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
) {
    val session = if (state.loggedIn) state.activeAccountName ?: "已登录" else "未登录"
    SettingsIconNavigationRow(
        "账号管理",
        session,
        SettingsRowIcon(SocialGlyph.User),
        { onAction(SettingsAction.OpenAccountManager) },
        count = state.accounts.size,
    )
}

private enum class SettingsConfirmation(
    val title: String,
    val description: String,
    val label: String,
    val action: SettingsAction,
) {
    ImageCache(
        "仅清理图片缓存？",
        "只移除本机已缓存的图片，下次查看时重新加载。保留离线列表、消息缓存、阅读位置、草稿和已保存的图片。",
        "确认清理",
        SettingsAction.ClearImageCache,
    ),
    Cache(
        "清理全部缓存？",
        "移除已缓存图片、离线列表、消息缓存和阅读位置，下次查看时需要重新加载。保留账号登录、屏蔽规则与草稿。",
        "确认清理",
        SettingsAction.ClearCache,
    ),
}
