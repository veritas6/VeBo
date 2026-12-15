package com.weiboreopen.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.weiboreopen.app.ui.settings.CacheStorageStats
import com.weiboreopen.app.ui.settings.SettingsAction
import com.weiboreopen.app.ui.settings.SettingsScreen
import com.weiboreopen.app.ui.settings.SettingsUiState
import com.weiboreopen.app.ui.settings.ThemeMode
import com.weiboreopen.app.ui.settings.applyToReaderPreferences
import com.weiboreopen.app.ui.settings.validateMuteRuleBackup
import com.weiboreopen.core.FeedPreferences
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleBackup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun SettingsPane(
    state: M0State,
    onBack: (() -> Unit)? = null,
    navigate: (AppPage) -> Unit,
) {
    val app = LocalAppWorkspace.current
    if (app.model.imageCacheObservation) {
        LaunchedEffect(app) {
            withContext(Dispatchers.IO) { observeTargetImageCache(app.model, "settings") }
        }
    }
    var storageStats by remember(app) { mutableStateOf(CacheStorageStats()) }
    var storageRefreshTick by remember(app) { mutableIntStateOf(0) }
    LaunchedEffect(app, storageRefreshTick) {
        storageStats = withContext(Dispatchers.IO) { measureCacheStorage(app) }
    }
    val rulesFlow = remember(app) { app.repository.observeMuteRules() }
    val feedFlow = remember(app) { app.repository.observeFeed(HOME_FEED) }
    val rules by rulesFlow.collectAsState(initial = emptyList())
    val feed by feedFlow.collectAsState(initial = null)
    val readerPrefs by app.model.readerPreferences.collectAsState()
    val preferences = feed?.preferences ?: FeedPreferences()
    val uiState =
        SettingsUiState(
            themeMode = ThemeMode.valueOf(state.appearance.name),
            palette = state.palette,
            defaultSortOrder = preferences.sortOrder,
            filterAds = preferences.filterAds,
            adBlockedTotal = feed?.adBlockedCount?.toLong() ?: 0,
            muteRules = rules,
            loggedIn = state.loggedIn,
            storageStats = storageStats,
            showDebugProbeEntry = BuildConfig.DEBUG,
            readerPreferences = readerPrefs,
            accounts = state.accounts,
            activeAccountName = state.accounts.firstOrNull { it.active }?.displayName,
        )
    SettingsScreen(
        state = uiState,
        onAction = { action ->
            app.settingsAction(action, navigate, preferences, rules) {
                storageRefreshTick++
            }
        },
        onBack = onBack,
    )
}

private fun AppWorkspace.settingsAction(
    action: SettingsAction,
    navigate: (AppPage) -> Unit,
    preferences: FeedPreferences,
    rules: List<MuteRule>,
    onStorageChanged: () -> Unit,
) {
    if (navigateSettingsPage(action, navigate)) return
    settingsExternalUrl(action)?.let {
        openLink(it)
        return
    }
    when (action) {
        is SettingsAction.ChangeTheme -> model.setAppearance(Appearance.valueOf(action.mode.name))
        is SettingsAction.ChangePalette -> model.setPalette(action.palette)
        is SettingsAction.ChangeFontScale,
        is SettingsAction.ChangeLineSpacing,
        is SettingsAction.SetFabOnLeft,
        is SettingsAction.SetComposeButtonHidden,
        is SettingsAction.SetHotTabHidden,
        is SettingsAction.UpdateReadingPreference,
        is SettingsAction.UpdateMediaReadingPreferences,
        is SettingsAction.SetLongPressToLike,
        -> model.updateReaderPreferences { action.applyToReaderPreferences(it) }
        is SettingsAction.AddMuteRule -> addRule(action.type, action.pattern)
        SettingsAction.SignOut -> model.signOut()
        SettingsAction.ExportMuteRules -> {
            context.copyPlainText("mute_rules", MuteRuleBackup.exportJson(rules))
            notice("已复制 ${rules.size} 条屏蔽规则到剪贴板")
        }
        is SettingsAction.ImportMuteRules -> importMuteRules(action.json)
        else -> scope.launch { updateSettings(action, preferences, onStorageChanged) }
    }
}

internal fun settingsExternalUrl(action: SettingsAction): String? =
    when (action) {
        SettingsAction.OpenWeiboServiceAgreement -> "https://www.weibo.com/signup/v5/protocol"
        SettingsAction.OpenWeiboPrivacyPolicy -> "https://privacy.weibo.com/policy"
        SettingsAction.OpenMessageHelp -> "https://kefu.weibo.com/faqdetail?id=12860"
        SettingsAction.OpenMentionHelp -> "https://kefu.weibo.com/faqdetail?id=19034"
        SettingsAction.OpenMessagePrivacyHelp -> "https://kefu.weibo.com/faqdetail?id=21617"
        SettingsAction.OpenBlockingHelp -> "https://kefu.weibo.com/faqdetail?id=13210"
        SettingsAction.OpenBlockedPostsHelp -> "https://kefu.weibo.com/faqdetail?id=21522"
        else -> null
    }

private fun navigateSettingsPage(
    action: SettingsAction,
    navigate: (AppPage) -> Unit,
): Boolean {
    val page =
        when (action) {
            SettingsAction.RevalidateSession -> AppPage.Login(addAccount = false)
            SettingsAction.OpenDebugProbe -> AppPage.Probe.takeIf { BuildConfig.DEBUG }
            SettingsAction.OpenAccountManager -> AppPage.AccountManager
            else -> return false
        }
    page?.let(navigate)
    return true
}

private fun AppWorkspace.importMuteRules(json: String) {
    scope.launch {
        val parsed = withContext(Dispatchers.Default) { validateMuteRuleBackup(json).getOrNull() }
        if (parsed == null) {
            notice("无法导入屏蔽规则，请粘贴完整的备份内容")
            return@launch
        }
        parsed.forEach { repository.putMuteRule(it) }
        notice("已导入 ${parsed.size} 条屏蔽规则")
    }
}

private suspend fun AppWorkspace.updateSettings(
    action: SettingsAction,
    preferences: FeedPreferences,
    onStorageChanged: () -> Unit,
) {
    when (action) {
        is SettingsAction.ChangeSortOrder -> {
            repository.setFeedPreferences(HOME_FEED, preferences.copy(sortOrder = action.order))
            source.database.feedState().updateGroupSortOrder(action.order.name)
        }
        is SettingsAction.SetAdFiltering ->
            repository.setFeedPreferences(HOME_FEED, preferences.copy(filterAds = action.enabled))
        is SettingsAction.SetMuteRuleEnabled -> repository.setMuteRuleEnabled(action.id, action.enabled)
        is SettingsAction.DeleteMuteRule -> repository.deleteMuteRule(action.id)
        is SettingsAction.RestoreMuteRule -> repository.putMuteRule(action.rule)
        SettingsAction.ClearCache -> {
            source.database.clearFeedCache()
            clearImageCache()
            closeMessagePage()
            onStorageChanged()
            notice("全部缓存已清理")
        }
        SettingsAction.ClearImageCache -> {
            clearImageCache(observe = true)
            onStorageChanged()
            notice("图片缓存已清理")
        }
        else -> Unit
    }
}

private fun measureCacheStorage(app: AppWorkspace): CacheStorageStats {
    val diskCache = app.model.images.diskCache
    val imageBytes =
        diskCache?.let { cache ->
            val measured = runCatching { cache.size }.getOrDefault(0L)
            if (measured > 0L) measured else directorySize(cache.directory.toFile())
        } ?: directorySize(File(app.context.cacheDir, "image_cache"))
    val dbName = app.source.database.openHelper.databaseName
    val offlineBytes =
        dbName?.let { name ->
            val dbFile = app.context.getDatabasePath(name)
            listOf(dbFile, File("${dbFile.path}-wal"), File("${dbFile.path}-shm"))
                .sumOf { file -> if (file.isFile) file.length() else 0L }
        } ?: 0L
    return CacheStorageStats(
        imageBytes = imageBytes.coerceAtLeast(0L),
        offlineBytes = offlineBytes.coerceAtLeast(0L),
        measured = true,
    )
}

private fun directorySize(file: File?): Long =
    when {
        file == null || !file.exists() -> 0L
        file.isFile -> file.length()
        else -> file.walkTopDown().filter(File::isFile).sumOf(File::length)
    }

private suspend fun AppWorkspace.clearImageCache(observe: Boolean = false) =
    withContext(Dispatchers.IO) {
        if (observe) observeTargetImageCache(model, "before")
        model.images.diskCache?.clear()
        model.images.memoryCache?.clear()
        if (observe) observeTargetImageCache(model, "after")
    }
