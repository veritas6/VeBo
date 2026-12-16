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
            note = null,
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
            value = totalLabel,
            emphasize = true,
            accentColor = colors.accent,
        )
        WeiboHairlineDivider()
        StorageMetricRow(
            title = "图片缓存",
            value = imageText,
            emphasize = false,
            accentColor = colors.textSecondary,
        )
        WeiboHairlineDivider()
        StorageMetricRow(
            title = "离线数据与消息缓存",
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
                note = null,
                icon = SettingsRowIcon(SocialGlyph.Trash),
                onClick = onClearImageCache,
                trailing = "清理",
            )
            WeiboHairlineDivider()
            SettingsIconNavigationRow(
                title = "清理全部缓存",
                note = null,
                icon = SettingsRowIcon(SocialGlyph.Folder),
                onClick = onClearAllCache,
                trailing = "清理",
            )
        }
        SettingsFootnote("不影响账号登录、屏蔽规则、草稿及系统相册文件。")
    }
}

@Composable
private fun StorageMetricRow(
    title: String,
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
        Text(
            title,
            style =
                if (emphasize) {
                    WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.SemiBold)
                } else {
                    WeiboTypography.bodyPrimary
                },
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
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
