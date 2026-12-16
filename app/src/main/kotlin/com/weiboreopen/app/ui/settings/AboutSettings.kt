package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.BuildConfig
import com.weiboreopen.app.R
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph

@Composable
internal fun AboutSettings(
    back: () -> Unit,
    onOpenUsageAndPrivacy: () -> Unit,
    scroll: ScrollState,
    project: ProjectUi,
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(LocalWeiboColors.current.background)) {
        Column(Modifier.fillMaxSize()) {
            SettingsTopBar("关于与帮助", back)
            Column(Modifier.weight(1f).verticalScroll(scroll).padding(bottom = WeiboSpacing.xLarge)) {
                SettingsSection("关于") {
                    Text(stringResource(R.string.app_name), style = WeiboTypography.titleMedium)
                    SettingsNote("版本 ${BuildConfig.VERSION_NAME}")
                    SettingsNote("开源协议 · GPL-3.0")
                }
                if (project.enabled) ProjectSection(project, onAction)
                SettingsInfoGroup(
                    "阅读帮助",
                    listOf(
                        "点首页分组标题可切换或管理分组。单击「微博」回最新，双击刷新。",
                        "隐藏发博按钮后，可在侧栏「草稿箱」新建微博。",
                    ),
                )
                SettingsSection("本机数据") {
                    SettingsNavigationRow(
                        "使用说明与隐私",
                        null,
                        null,
                        onOpenUsageAndPrivacy,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProjectSection(
    project: ProjectUi,
    onAction: (SettingsAction) -> Unit,
) {
    val failed = project.phase == UpdatePhase.Failed
    val note =
        when (project.phase) {
            UpdatePhase.Checking -> "正在检查新版本…"
            UpdatePhase.Current -> "当前已是最新版本（v${BuildConfig.VERSION_NAME}）"
            UpdatePhase.Failed -> project.reason.ifEmpty { "暂时无法检查更新" } + " · 点击重试"
            else -> null
        }
    SettingsSection("开源项目") {
        SettingsIconNavigationRow(
            "在 GitHub 上支持 VeBo",
            null,
            SettingsRowIcon(SocialGlyph.Favorite, trailingGlyph = SocialGlyph.ExternalLink),
            { onAction(SettingsAction.Project(ProjectCommand.Repository)) },
        )
        WeiboHairlineDivider()
        SettingsIconNavigationRow(
            "检查更新",
            note,
            SettingsRowIcon(SocialGlyph.Refresh),
            when (project.phase) {
                UpdatePhase.Checking -> null
                else -> ({ onAction(SettingsAction.Project(ProjectCommand.Check)) })
            },
        )
        if (failed) {
            SettingsNavigationRow("查看发布页面", null, null, {
                onAction(SettingsAction.Project(ProjectCommand.Releases))
            })
        }
        WeiboHairlineDivider()
        SettingsIconNavigationRow(
            "反馈问题",
            "请勿附带账号凭据或 Cookie。",
            SettingsRowIcon(SocialGlyph.Comment, trailingGlyph = SocialGlyph.ExternalLink),
            { onAction(SettingsAction.Project(ProjectCommand.Issues)) },
        )
    }
}

@Composable
internal fun UsageAndPrivacySettings(
    back: () -> Unit,
    modifier: Modifier = Modifier,
) {
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(LocalWeiboColors.current.background)) {
        Column(Modifier.fillMaxSize()) {
            SettingsTopBar("使用说明与隐私", back)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = WeiboSpacing.xLarge)) {
                SettingsInfoGroup(
                    "登录与会话",
                    listOf("登录在微博官方页面完成。账号会话加密保存在本应用的私有存储中。"),
                )
                SettingsInfoGroup(
                    "开源项目与更新",
                    listOf("仅在手动检查更新时访问 GitHub Releases，不附带微博凭据或设备标识。外链在外部应用打开。"),
                )
                LocalDataNotes()
            }
        }
    }
}

@Composable
private fun LocalDataNotes() {
    SettingsInfoGroup(
        "本机数据和清理",
        listOf(
            "离线内容、阅读位置与草稿按账号保存在本机。移除账号会一并清除，不影响微博云端内容和系统相册。",
            "图片缓存由全部账号共用，可在「存储与缓存」中单独清理。",
        ),
    )
}

@Composable
private fun SettingsInfoGroup(
    title: String,
    notes: List<String>,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = WeiboSpacing.large)
            .padding(top = 16.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
    ) {
        Text(
            title,
            modifier = Modifier.semantics { heading() },
            style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textSecondary,
        )
        notes.forEach { note ->
            Text(
                note,
                style = WeiboTypography.caption,
                color = colors.textTertiary,
            )
        }
    }
}
