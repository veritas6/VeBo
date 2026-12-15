package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph

@Composable
internal fun StorageEntrySection(
    sizeLabel: String,
    onOpenStorage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection("存储与缓存", modifier) {
        SettingsNavigationRow(
            title = "存储与缓存",
            note = "查看图片与离线缓存占用，按需清理本机缓存",
            trailing = sizeLabel,
            onClick = onOpenStorage,
        )
    }
}

@Composable
internal fun StorageUsageSection(
    stats: CacheStorageStats,
    totalLabel: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val imageText = if (stats.measured) formatStorageBytes(stats.imageBytes) else "计算中…"
    val offlineText = if (stats.measured) formatStorageBytes(stats.offlineBytes) else "计算中…"
    SettingsSection("空间占用", modifier) {
        StorageMetricRow(
            title = "本机缓存总占用",
            note = "仅统计本应用本机缓存目录与当前账号离线缓存",
            value = totalLabel,
            emphasize = true,
            accentColor = colors.accent,
        )
        WeiboHairlineDivider()
        StorageMetricRow(
            title = "图片缓存",
            note = "微博配图、头像与表情磁盘缓存",
            value = imageText,
            emphasize = false,
            accentColor = colors.textSecondary,
        )
        WeiboHairlineDivider()
        StorageMetricRow(
            title = "离线数据与消息缓存",
            note = "离线时间线、阅读锚点与消息列表缓存",
            value = offlineText,
            emphasize = false,
            accentColor = colors.textSecondary,
        )
    }
}

@Composable
internal fun StorageCleanupSection(
    onClearImageCache: () -> Unit,
    onClearAllCache: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        SettingsSection("清理选项") {
            SettingsIconNavigationRow(
                title = "仅清理图片缓存",
                note = "保留离线列表、消息缓存、阅读位置与草稿",
                icon = SettingsRowIcon(SocialGlyph.Trash),
                onClick = onClearImageCache,
                trailing = "清理",
            )
            WeiboHairlineDivider()
            SettingsIconNavigationRow(
                title = "清理全部缓存（含离线与阅读位置）",
                note = "移除已缓存图片、离线时间线、消息缓存和阅读位置",
                icon = SettingsRowIcon(SocialGlyph.Folder),
                onClick = onClearAllCache,
                trailing = "清理",
            )
        }
        SettingsFootnote("清理缓存不会删除账号登录状态、屏蔽规则、草稿以及已保存到系统相册的图片与视频。")
    }
}

@Composable
private fun StorageMetricRow(
    title: String,
    note: String,
    value: String,
    emphasize: Boolean,
    accentColor: Color,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.medium),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style =
                    if (emphasize) {
                        WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.SemiBold)
                    } else {
                        WeiboTypography.bodyPrimary
                    },
                color = colors.textPrimary,
            )
            SettingsNote(note)
        }
        Text(
            value,
            style =
                if (emphasize) {
                    WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                } else {
                    WeiboTypography.labelMedium
                },
            color = accentColor,
        )
    }
}
