package com.weiboreopen.app.ui.settings

import androidx.compose.runtime.Immutable
import com.weiboreopen.app.design.WeiboPalette
import com.weiboreopen.core.AccountSummary
import com.weiboreopen.core.FontScale
import com.weiboreopen.core.LineSpacing
import com.weiboreopen.core.ReaderPreferences
import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleType

@Immutable
enum class ThemeMode { System, Light, Dark }

@Immutable
data class CacheStorageStats(
    val imageBytes: Long = 0L,
    val offlineBytes: Long = 0L,
    val measured: Boolean = false,
) {
    val totalBytes: Long get() = (imageBytes + offlineBytes).coerceAtLeast(0L)
}

fun formatStorageBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < BYTES_PER_KB -> "$safe B"
        safe < BYTES_PER_MB -> "${safe / BYTES_PER_KB} KB"
        safe < BYTES_PER_GB -> String.format(java.util.Locale.US, "%.1f MB", safe.toDouble() / BYTES_PER_MB)
        else -> String.format(java.util.Locale.US, "%.2f GB", safe.toDouble() / BYTES_PER_GB)
    }
}

private const val BYTES_PER_KB = 1_024L
private const val BYTES_PER_MB = 1_024L * 1_024L
private const val BYTES_PER_GB = 1_024L * 1_024L * 1_024L

/** [muteRules] is an immutable snapshot owned by the caller. */
@Immutable
data class SettingsUiState(
    val themeMode: ThemeMode = ThemeMode.System,
    val palette: WeiboPalette = WeiboPalette.Blue,
    val defaultSortOrder: FeedSortOrder = FeedSortOrder.OldestFirst,
    val filterAds: Boolean = true,
    val adBlockedTotal: Long = 0,
    val muteRules: List<MuteRule> = emptyList(),
    val loggedIn: Boolean = false,
    val cacheSizeText: String? = null,
    val storageStats: CacheStorageStats = CacheStorageStats(),
    val readerPreferences: ReaderPreferences = ReaderPreferences(),
    val accounts: List<AccountSummary> = emptyList(),
    val activeAccountName: String? = null,
    val project: ProjectUi = ProjectUi(),
) {
    val displayCacheSize: String
        get() = cacheSizeText ?: if (storageStats.measured) formatStorageBytes(storageStats.totalBytes) else "计算中…"

    fun muteRuleInputError(
        type: MuteRuleType,
        input: String,
    ): String? {
        val normalized = normalizeMuteRulePattern(type, input)
        return when {
            normalized == null -> type.invalidPatternMessage()
            muteRules.any { it.matchesPattern(type, normalized) } -> "已有相同的屏蔽规则。"
            else -> null
        }
    }

    fun withAddedMuteRule(rule: MuteRule): SettingsUiState {
        val pattern = normalizeMuteRulePattern(rule.type, rule.pattern) ?: return this
        val duplicate = muteRules.any { it.id == rule.id || it.matchesPattern(rule.type, pattern) }
        return if (duplicate) this else copy(muteRules = muteRules + rule.copy(pattern = pattern))
    }

    fun withMuteRuleEnabled(
        id: String,
        enabled: Boolean,
    ): SettingsUiState = copy(muteRules = muteRules.map { if (it.id == id) it.copy(enabled = enabled) else it })

    fun withoutMuteRule(id: String): SettingsUiState = copy(muteRules = muteRules.filterNot { it.id == id })
}

sealed interface SettingsAction {
    data class Project(
        val command: ProjectCommand,
    ) : SettingsAction

    data class ChangePalette(
        val palette: WeiboPalette,
    ) : SettingsAction

    data class ChangeTheme(
        val mode: ThemeMode,
    ) : SettingsAction

    data class ChangeSortOrder(
        val order: FeedSortOrder,
    ) : SettingsAction

    data class SetAdFiltering(
        val enabled: Boolean,
    ) : SettingsAction

    data class AddMuteRule(
        val type: MuteRuleType,
        val pattern: String,
    ) : SettingsAction

    data class SetMuteRuleEnabled(
        val id: String,
        val enabled: Boolean,
    ) : SettingsAction

    data class DeleteMuteRule(
        val id: String,
    ) : SettingsAction

    /** Reinstate the original rule, including its identity and enabled state. */
    data class RestoreMuteRule(
        val rule: MuteRule,
    ) : SettingsAction

    data object RevalidateSession : SettingsAction

    data object ClearCache : SettingsAction

    data object ClearImageCache : SettingsAction

    data object SignOut : SettingsAction

    data class ChangeFontScale(
        val scale: FontScale,
    ) : SettingsAction

    data class ChangeLineSpacing(
        val spacing: LineSpacing,
    ) : SettingsAction

    data class SetFabOnLeft(
        val left: Boolean,
    ) : SettingsAction

    data class SetComposeButtonHidden(
        val hidden: Boolean,
    ) : SettingsAction

    data class UpdateMediaReadingPreferences(
        val transform: (com.weiboreopen.core.MediaReadingPreferences) -> com.weiboreopen.core.MediaReadingPreferences,
    ) : SettingsAction

    data class UpdateReadingPreference(
        val transform: (ReaderPreferences) -> ReaderPreferences,
    ) : SettingsAction

    data class SetHotTabHidden(
        val hidden: Boolean,
    ) : SettingsAction

    data class SetLongPressToLike(
        val enabled: Boolean,
    ) : SettingsAction

    data object OpenAccountManager : SettingsAction

    data object ExportMuteRules : SettingsAction

    data class ImportMuteRules(
        val json: String,
    ) : SettingsAction
}

internal fun SettingsAction.applyToReaderPreferences(preferences: ReaderPreferences): ReaderPreferences =
    when (this) {
        is SettingsAction.ChangeFontScale -> preferences.copy(fontScale = scale)
        is SettingsAction.ChangeLineSpacing -> preferences.copy(lineSpacing = spacing)
        is SettingsAction.SetFabOnLeft -> preferences.copy(fabOnLeft = left, hideComposeButton = false)
        is SettingsAction.SetComposeButtonHidden -> preferences.copy(hideComposeButton = hidden)
        is SettingsAction.SetHotTabHidden -> preferences.copy(hideHotTab = hidden)
        is SettingsAction.UpdateReadingPreference -> transform(preferences)
        is SettingsAction.UpdateMediaReadingPreferences ->
            preferences.copy(
                mediaReading = transform(preferences.mediaReading),
            )
        is SettingsAction.SetLongPressToLike -> preferences.copy(longPressToLike = enabled)
        else -> preferences
    }

internal enum class RuleCategory(
    val label: String,
    val types: List<MuteRuleType>,
) {
    Keyword("关键词", listOf(MuteRuleType.KEYWORD)),
    User("用户", listOf(MuteRuleType.USER_NAME, MuteRuleType.USER_ID)),
    Topic("话题", listOf(MuteRuleType.TOPIC)),
    Source("来源", listOf(MuteRuleType.SOURCE)),
    BlockedUser("本机黑名单", listOf(MuteRuleType.BLOCKED_USER)),
}

internal fun normalizeMuteRulePattern(
    type: MuteRuleType,
    input: String,
): String? {
    val trimmed = input.trim()
    val pattern =
        when (type) {
            MuteRuleType.KEYWORD -> trimmed
            MuteRuleType.USER_NAME -> trimmed.removePrefix("@").trim()
            MuteRuleType.USER_ID, MuteRuleType.BLOCKED_USER ->
                trimmed.takeIf { it.all { digit -> digit in '0'..'9' } }.orEmpty()
            MuteRuleType.TOPIC ->
                trimmed
                    .removeSurrounding("#")
                    .trim()
                    .takeUnless { '#' in it }
                    .orEmpty()
            MuteRuleType.SOURCE -> trimmed
        }
    return pattern.takeIf { it.isNotEmpty() && '\n' !in it && '\r' !in it }
}

private fun MuteRule.matchesPattern(
    otherType: MuteRuleType,
    normalized: String,
): Boolean = type == otherType && normalizeMuteRulePattern(type, pattern).equals(normalized, ignoreCase = true)

private fun MuteRuleType.invalidPatternMessage(): String =
    when (this) {
        MuteRuleType.KEYWORD -> "请输入单行关键词。"
        MuteRuleType.USER_NAME -> "请输入微博昵称。"
        MuteRuleType.USER_ID -> "请输入数字用户 ID。"
        MuteRuleType.TOPIC -> "请输入一个完整话题，如 #城市散步#。"
        MuteRuleType.SOURCE -> "请输入客户端来源名称。"
        MuteRuleType.BLOCKED_USER -> "请输入数字用户 ID。"
    }

enum class ProjectCommand {
    Repository,
    Issues,
    Check,
    Releases,
    Download,
    Cancel,
    Dismiss,
    Authorize,
    Install,
    DismissInvite,
    SupportInvite,
    SeenInvite,
}

enum class UpdatePhase { Idle, Checking, Current, Failed, Available, Downloading, DownloadFailed, Permission, Ready }

@Immutable
data class ProjectUi(
    val enabled: Boolean = true,
    val invite: Boolean = false,
    val active: Boolean = true,
    val phase: UpdatePhase = UpdatePhase.Idle,
    val version: String = "",
    val notes: String = "",
    val hasApk: Boolean = false,
    val downloaded: Long = 0,
    val total: Long? = null,
    val reason: String = "",
)
