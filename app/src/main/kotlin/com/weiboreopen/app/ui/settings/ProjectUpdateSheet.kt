package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSheetDragHandle
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import java.util.Locale

private const val MAX_NOTE_LINES = 6
private const val BYTES_IN_MB = 1_048_576.0
private const val PERCENT = 100

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectUpdateSheet(
    project: ProjectUi,
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val phase = project.phase
    when (phase) {
        UpdatePhase.Idle, UpdatePhase.Checking, UpdatePhase.Current, UpdatePhase.Failed -> return
        else -> Unit
    }
    val colors = LocalWeiboColors.current
    val submit = { command: ProjectCommand -> onAction(SettingsAction.Project(command)) }
    ModalBottomSheet(
        onDismissRequest = {
            submit(if (phase == UpdatePhase.Downloading) ProjectCommand.Cancel else ProjectCommand.Dismiss)
        },
        modifier = modifier,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.glassSheet,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = WeiboRadius.sheet, topEnd = WeiboRadius.sheet),
        dragHandle = { WeiboSheetDragHandle() },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = WeiboSpacing.xLarge, vertical = WeiboSpacing.large),
            verticalArrangement = Arrangement.spacedBy(WeiboSpacing.medium),
        ) {
            ReleaseSummary(project)
            WeiboHairlineDivider()
            if (phase == UpdatePhase.Downloading) {
                DownloadProgress(project)
                WeiboButton(
                    "取消下载",
                    { submit(ProjectCommand.Cancel) },
                    Modifier.fillMaxWidth(),
                    WeiboButtonVariant.Tonal,
                )
            } else {
                UpdateActions(project, submit)
            }
        }
    }
}

@Composable
private fun ReleaseSummary(project: ProjectUi) {
    val version = project.version.removePrefix("v").removePrefix("V")
    val title = if (version.isBlank()) "VeBo 新版本" else "VeBo v$version"
    Text(title, style = WeiboTypography.titleLarge)
    if (project.hasApk && project.phase != UpdatePhase.Downloading) {
        project.total?.takeIf { it > 0 }?.let { SettingsNote("安装包 ${megabytes(it)}") }
    }
    if (project.notes.isNotBlank()) {
        Text(
            project.notes.trim(),
            style = WeiboTypography.bodySecondary,
            color = LocalWeiboColors.current.textSecondary,
            maxLines = MAX_NOTE_LINES,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun UpdateActions(
    project: ProjectUi,
    submit: (ProjectCommand) -> Unit,
) {
    val webOnly = project.phase == UpdatePhase.Available && !project.hasApk
    when (project.phase) {
        UpdatePhase.Available ->
            if (webOnly) {
                SettingsNote("此版本未提供安装包，可前往 GitHub Releases 查看。")
                WeiboButton("GitHub Releases", { submit(ProjectCommand.Releases) }, Modifier.fillMaxWidth())
            } else {
                WeiboButton("直接下载更新", { submit(ProjectCommand.Download) }, Modifier.fillMaxWidth())
            }
        UpdatePhase.DownloadFailed -> {
            val detail = if (project.reason.isBlank()) "" else " · ${project.reason}"
            Text("下载失败$detail", color = LocalWeiboColors.current.danger, style = WeiboTypography.bodySecondary)
            WeiboButton("重试下载", { submit(ProjectCommand.Download) }, Modifier.fillMaxWidth())
        }
        UpdatePhase.Permission -> {
            SettingsNote("需要允许 VeBo 安装未知应用，授权后即可直接安装")
            WeiboButton("前往系统授权", { submit(ProjectCommand.Authorize) }, Modifier.fillMaxWidth())
        }
        UpdatePhase.Ready -> WeiboButton("立即安装", { submit(ProjectCommand.Install) }, Modifier.fillMaxWidth())
        else -> return
    }
    Row(Modifier.fillMaxWidth()) {
        if (!webOnly) {
            WeiboButton(
                if (project.phase == UpdatePhase.DownloadFailed) "改为打开 Releases 页面 ↗" else "在 GitHub 查看 Releases ↗",
                { submit(ProjectCommand.Releases) },
                Modifier.weight(2f),
                WeiboButtonVariant.Ghost,
            )
        }
        WeiboButton("暂不", { submit(ProjectCommand.Dismiss) }, Modifier.weight(1f), WeiboButtonVariant.Ghost)
    }
}

@Composable
private fun DownloadProgress(project: ProjectUi) {
    val colors = LocalWeiboColors.current
    val downloaded = project.downloaded.coerceAtLeast(0L)
    val total = project.total?.takeIf { it > 0L }
    if (total == null) {
        SettingsNote("已下载 ${megabytes(downloaded)}")
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.borderSubtle)
    } else {
        val fraction = downloaded.coerceAtMost(total).toDouble() / total
        SettingsNote("已下载 ${megabytes(downloaded)} / ${megabytes(total)} · ${(fraction * PERCENT).toInt()}%")
        LinearProgressIndicator(
            progress = { fraction.toFloat() },
            modifier = Modifier.fillMaxWidth(),
            color = colors.accent,
            trackColor = colors.borderSubtle,
        )
    }
}

private fun megabytes(bytes: Long): String = String.format(Locale.US, "%.1f MB", bytes / BYTES_IN_MB)
