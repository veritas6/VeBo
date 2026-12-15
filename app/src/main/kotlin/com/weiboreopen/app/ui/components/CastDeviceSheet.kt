package com.weiboreopen.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography

@Immutable
data class CastDeviceItem(
    val id: String,
    val name: String,
)

@Immutable
data class CastDeviceUiState(
    val devices: List<CastDeviceItem> = emptyList(),
    val discovering: Boolean = true,
    val connectingId: String? = null,
    val error: String? = null,
    val systemPlayerEnabled: Boolean = true,
) {
    val systemPlayerHint: String? get() = "离线样本暂不支持系统投屏".takeUnless { systemPlayerEnabled }
}

internal fun systemPlayerAvailable(videoUrl: String): Boolean = videoUrl.startsWith("https://")

/** Device IDs are stable keys mapped to DlnaDevice instances by the caller. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastDeviceSheet(
    state: CastDeviceUiState,
    onDeviceClick: (CastDeviceItem) -> Unit,
    onSystemPlayer: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        containerColor = colors.surfaceElevated,
        shape = RoundedCornerShape(topStart = WeiboRadius.sheet, topEnd = WeiboRadius.sheet),
    ) {
        WeiboAdaptiveContainer {
            Column(Modifier.padding(horizontal = WeiboSpacing.listHorizontal).padding(bottom = WeiboSpacing.large)) {
                Text("投屏", color = colors.textPrimary, style = WeiboTypography.titleMedium)
                val status =
                    when {
                        state.error != null -> state.error
                        state.discovering -> "正在查找同一网络中的设备…"
                        state.devices.isEmpty() -> "暂未找到投屏设备"
                        else -> null
                    }
                if (status != null) {
                    Text(
                        status,
                        modifier = Modifier.padding(vertical = WeiboSpacing.small),
                        color =
                            if (state.error ==
                                null
                            ) {
                                colors.textSecondary
                            } else {
                                colors.danger
                            },
                        style = WeiboTypography.bodySecondary,
                    )
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                    items(items = state.devices, key = { it.id }, contentType = { "cast-device" }) { device ->
                        CastDeviceRow(device, state.connectingId, onDeviceClick)
                    }
                }
                WeiboHairlineDivider()
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = WeiboSpacing.minTouchTarget),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    InlineAction(
                        "使用系统播放器/投屏",
                        Modifier.fillMaxWidth(),
                        enabled = state.systemPlayerEnabled,
                        onClick = onSystemPlayer,
                    )
                }
                state.systemPlayerHint?.let { Text(it, color = colors.textSecondary, style = WeiboTypography.caption) }
            }
        }
    }
}

@Composable
private fun CastDeviceRow(
    device: CastDeviceItem,
    connectingId: String?,
    onClick: (CastDeviceItem) -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = WeiboSpacing.minTouchTarget)
                .clickable(enabled = connectingId == null, role = Role.Button) { onClick(device) },
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SocialIcon(SocialGlyph.Cast, colors.textSecondary)
        Text(device.name, Modifier.weight(1f), color = colors.textPrimary, style = WeiboTypography.bodySecondary)
        if (connectingId == device.id) Text("连接中…", color = colors.textSecondary, style = WeiboTypography.caption)
    }
}
