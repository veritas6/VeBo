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
                        "点击首页分组标题切换或管理分组。逆序阅读记住上次位置；单击微博导航回最新，双击刷新。",
                        "在详情页长按正文或评论选择文字，拖动选区后复制。写微博按钮隐藏时可从侧栏草稿箱新建。",
                        "一键已读和分组排序是本机偏好。我的评论记录仅包含本机成功发送内容。",
                    ),
                )
                SettingsSection("本机数据") {
                    SettingsNavigationRow(
                        "使用说明与隐私",
                        "登录、缓存、草稿与账号移除",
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
    val version = "当前版本 v${BuildConfig.VERSION_NAME}"
    val note =
        when (project.phase) {
            UpdatePhase.Checking -> "正在检查新版本…"
            UpdatePhase.Current -> "当前已是最新版本（v${BuildConfig.VERSION_NAME}）"
            UpdatePhase.Failed -> project.reason.ifEmpty { "暂时无法检查更新" } + " · 点击重试"
            else -> "$version · 手动检查更新"
        }
    SettingsSection("开源项目") {
        SettingsIconNavigationRow(
            "在 GitHub 上支持 VeBo",
            "如果用得顺手，欢迎给项目点颗星。",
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
            SettingsNavigationRow("查看发布页面", "在 GitHub 查看全部版本", null, {
                onAction(SettingsAction.Project(ProjectCommand.Releases))
            })
        }
        WeiboHairlineDivider()
        SettingsIconNavigationRow(
            "反馈问题",
            "在 GitHub Issues 提交问题或建议，请勿附带账号凭据。",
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
                    listOf(
                        "手动检查更新时，VeBo 才会查询 GitHub 公开的 Releases 接口。选择直接下载后才获取安装包，由系统确认安装。",
                        "检查和下载不附带微博凭据和设备标识，也不会发送账号信息。项目和反馈链接会在外部应用中打开。",
                        "为避免重复邀请，本机仅保存活跃天数、最近活跃日期和是否已关闭邀请。",
                    ),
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
            "离线内容、阅读位置、草稿和草稿附件按账号在本机管理。退出或移除账号前请确认未发送的草稿。",
            "图片缓存由应用共用。「仅清理图片缓存」只清理缓存的图片。" +
                "「清理全部缓存（含离线与阅读位置）」还会清理当前账号的离线内容和阅读位置，两项都保留草稿和附件。",
            "移除账号会删除该账号的本机登录状态、离线内容、草稿和应用内附件。" +
                "退出所有账号会清理所有账号的这些数据。移除最后一个账号或退出所有账号时，也会清理未领取的待处理分享。",
            "微博账号和已发布内容仍由微博管理。已存入相册的文件仍保留，共用的图片磁盘缓存可在设置中清理。",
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
