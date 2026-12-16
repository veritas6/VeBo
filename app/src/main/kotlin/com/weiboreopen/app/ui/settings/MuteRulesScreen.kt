package com.weiboreopen.app.ui.settings

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.CapsuleTextField
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleBackup
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val RULE_UNDO_MILLIS = 4_000L

@Composable
fun MuteRulesScreen(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var category by rememberSaveable { mutableStateOf(RuleCategory.Keyword) }
    var importOpen by rememberSaveable { mutableStateOf(false) }
    var pendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val latestAction by rememberUpdatedState(onAction)
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(LocalWeiboColors.current.background).imePadding()) {
        Column(Modifier.fillMaxSize()) {
            SettingsTopBar("本机屏蔽规则", onBack) {
                BackupMenu(state, onAction, { importOpen = true }, snackbar)
            }
            LazyColumn(Modifier.weight(1f)) {
                muteRuleSettings(state, category, { category = it }, onAction, { pendingDeleteId = it.id })
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    if (importOpen) {
        ImportMuteRulesDialog(onDismiss = { importOpen = false }, onImport = {
            onAction(SettingsAction.ImportMuteRules(it))
            importOpen = false
        })
    }
    state.muteRules.firstOrNull { it.id == pendingDeleteId }?.let { rule ->
        WeiboDestructiveDialog("删除屏蔽规则？", rule.pattern, "删除", { pendingDeleteId = null }, {
            pendingDeleteId = null
            onAction(SettingsAction.DeleteMuteRule(rule.id))
            snackbar.currentSnackbarData?.dismiss()
            scope.launch {
                if (showRuleRemoved(snackbar) == SnackbarResult.ActionPerformed) {
                    latestAction(SettingsAction.RestoreMuteRule(rule))
                }
            }
        })
    }
}

private suspend fun showRuleRemoved(host: SnackbarHostState): SnackbarResult? =
    withTimeoutOrNull(RULE_UNDO_MILLIS) {
        host.showSnackbar("已删除屏蔽规则", actionLabel = "撤销", duration = SnackbarDuration.Indefinite)
    }

@Composable
private fun BackupMenu(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    onImport: () -> Unit,
    snackbar: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    androidx.compose.foundation.layout.Box(modifier) {
        WeiboButton("备份", { expanded = true }, Modifier.heightIn(min = 48.dp), WeiboButtonVariant.Ghost)
        com.weiboreopen.app.design.WeiboDropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("导出 JSON · 复制") }, onClick = {
                expanded = false
                val json = MuteRuleBackup.exportJson(state.muteRules)
                onAction(SettingsAction.ExportMuteRules)
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("屏蔽规则", json)))
                    snackbar.showSnackbar("已复制屏蔽规则到剪贴板")
                }
            })
            DropdownMenuItem(text = { Text("导入 JSON") }, onClick = {
                expanded = false
                onImport()
            })
        }
    }
}

private val BackupInputLines = 3..6

@Composable
private fun ImportMuteRulesDialog(
    onDismiss: () -> Unit,
    onImport: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var raw by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val colors = LocalWeiboColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text("导入屏蔽规则", style = WeiboTypography.titleMedium) },
        text = {
            Column {
                SettingsNote("粘贴之前导出的 JSON 备份。")
                CapsuleTextField(
                    value = raw,
                    onValueChange = {
                        raw = it
                        error = null
                    },
                    label = "JSON 备份",
                    errorMessage = error,
                    lines = BackupInputLines,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, style = WeiboTypography.caption, color = colors.danger) }
            }
        },
        dismissButton = { WeiboButton("取消", onDismiss, Modifier.heightIn(min = 48.dp), WeiboButtonVariant.Ghost) },
        confirmButton = {
            WeiboButton("导入", onClick = {
                val parsed = validateMuteRuleBackup(raw)
                if (parsed.isSuccess) {
                    onImport(MuteRuleBackup.exportJson(parsed.getOrThrow()))
                } else {
                    error = "备份格式无效，请检查是否为完整的屏蔽规则 JSON。"
                }
            }, modifier = Modifier.heightIn(min = 48.dp), enabled = raw.isNotBlank())
        },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
    )
}

internal fun validateMuteRuleBackup(raw: String): Result<List<MuteRule>> =
    MuteRuleBackup.decodeJson(raw).mapCatching { rules ->
        require(rules.map { it.id }.distinct().size == rules.size)
        rules
            .map { rule ->
                val pattern = requireNotNull(normalizeMuteRulePattern(rule.type, rule.pattern))
                require(rule.id.isNotBlank())
                rule.copy(pattern = pattern)
            }.distinctBy { it.type to it.pattern.lowercase() }
    }
