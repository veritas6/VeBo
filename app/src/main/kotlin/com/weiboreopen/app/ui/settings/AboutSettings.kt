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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.BuildConfig
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography

@Composable
internal fun AboutSettings(
    debugAvailable: Boolean,
    back: () -> Unit,
    onAction: (SettingsAction) -> Unit,
    onOpenUsageAndPrivacy: () -> Unit,
    scroll: ScrollState,
    modifier: Modifier = Modifier,
) {
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(LocalWeiboColors.current.background)) {
        Column(Modifier.fillMaxSize()) {
            SettingsTopBar("关于与帮助", back)
            Column(Modifier.weight(1f).verticalScroll(scroll).padding(bottom = WeiboSpacing.xLarge)) {
                SettingsSection("关于") {
                    androidx.compose.material3.Text(
                        "微博阅读客户端",
                        style = com.weiboreopen.app.design.WeiboTypography.titleMedium,
                    )
                    SettingsNote("版本 ${BuildConfig.VERSION_NAME} · ${BuildConfig.VERSION_CODE}")
                    SettingsNote("0.1.0 · 首个开发版本：本地阅读锚点、分组、正文与评论、搜索、消息、媒体及阅读偏好。")
                }
                SettingsInfoGroup(
                    "阅读帮助",
                    listOf(
                        "点击首页分组标题切换或管理分组。逆序阅读记住上次位置；单击微博导航回最新，双击刷新。",
                        "长按正文或评论选择文字，拖动选区后复制。写微博按钮隐藏时可从侧栏草稿箱新建。",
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
                if (BuildConfig.DEBUG && debugAvailable) {
                    SettingsSection("调试工具") {
                        SettingsNavigationRow("本地测试与诊断", null, null, { onAction(SettingsAction.OpenDebugProbe) })
                    }
                }
            }
        }
    }
}

@Composable
internal fun UsageAndPrivacySettings(
    back: () -> Unit,
    onAction: (SettingsAction) -> Unit,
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
                LocalDataNotes()
                SettingsSection("微博服务 · 官方资料") {
                    SettingsNavigationRow("微博服务使用协议", "在浏览器中查看", null, {
                        onAction(SettingsAction.OpenWeiboServiceAgreement)
                    })
                    WeiboHairlineDivider()
                    SettingsNavigationRow("微博隐私政策", "在浏览器中查看", null, {
                        onAction(SettingsAction.OpenWeiboPrivacyPolicy)
                    })
                }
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
            "图片缓存由应用共用。设置中的「清理图片缓存」只清理缓存的图片。" +
                "「图片与离线缓存」还会清理当前账号的离线内容和阅读位置，两项都保留草稿和附件。",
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
