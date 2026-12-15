package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.LauncherIcon
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboTypography

@Composable
internal fun LauncherIconSettings(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var selected by remember(context) { mutableStateOf(LauncherIcon.current(context)) }
    val colors = LocalWeiboColors.current
    SettingsSection("桌面图标", modifier) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "启动图标样式",
                    color = colors.textPrimary,
                    style = WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.Medium),
                )
                SettingsNote("选择夜读鸮可恢复默认图标，桌面更新可能稍有延迟。")
            }
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LauncherIcon.entries.forEach { icon ->
                    LauncherIconTile(
                        icon = icon,
                        active = selected == icon,
                        onSelect = {
                            icon.select(context)
                            selected = LauncherIcon.current(context)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LauncherIconTile(
    icon: LauncherIcon,
    active: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val outerShape = RoundedCornerShape(13.dp)
    val iconShape = RoundedCornerShape(10.dp)
    Column(
        modifier
            .selectable(selected = active, role = Role.RadioButton, onClick = onSelect),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .then(if (active) Modifier.border(2.dp, colors.accent, outerShape) else Modifier)
                .padding(3.dp),
        ) {
            Image(
                painterResource(icon.previewDrawable),
                contentDescription = null,
                modifier = Modifier.size(40.dp).clip(iconShape),
            )
        }
        Text(
            icon.label,
            color = if (active) colors.accent else colors.textSecondary,
            style =
                WeiboTypography.caption.copy(
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                ),
        )
    }
}
