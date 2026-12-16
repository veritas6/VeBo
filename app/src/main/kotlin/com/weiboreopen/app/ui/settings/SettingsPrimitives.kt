package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.SocialIconButton

@Composable
internal fun SettingsSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Column(modifier.fillMaxWidth().background(colors.surface).padding(top = 18.dp)) {
        Text(
            title,
            modifier = Modifier.padding(horizontal = 18.dp).padding(bottom = 6.dp).semantics { heading() },
            style = WeiboTypography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textTertiary,
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
        ) {
            content()
        }
        WeiboHairlineDivider(Modifier.padding(top = 10.dp))
    }
}

@Composable
internal fun SettingsNote(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text,
        modifier = modifier,
        style = WeiboTypography.tabularCaption,
        color = LocalWeiboColors.current.textSecondary,
    )
}

@Composable
internal fun SettingsFootnote(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text,
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp),
        style = WeiboTypography.caption,
        color = LocalWeiboColors.current.textTertiary,
    )
}

@Immutable
internal data class SettingsRowIcon(
    val glyph: SocialGlyph,
    val tint: Color = Color.Unspecified,
    val trailingGlyph: SocialGlyph? = SocialGlyph.ChevronRight,
)

@Immutable
private data class SettingsRowMeta(
    val trailing: String? = null,
    val count: Int = 0,
    val leadingIcon: SettingsRowIcon? = null,
)

@Composable
internal fun SettingsNavigationRow(
    title: String,
    note: String?,
    trailing: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    count: Int = 0,
) {
    SettingsNavigationRowContent(title, note, SettingsRowMeta(trailing, count), onClick, modifier)
}

@Composable
internal fun SettingsIconNavigationRow(
    title: String,
    note: String?,
    icon: SettingsRowIcon,
    onClick: (() -> Unit)?,
    trailing: String? = null,
    count: Int = 0,
) {
    SettingsNavigationRowContent(title, note, SettingsRowMeta(trailing, count, icon), onClick, Modifier)
}

@Composable
private fun SettingsNavigationRowContent(
    title: String,
    note: String?,
    meta: SettingsRowMeta,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable(enabled = onClick != null, role = Role.Button) { onClick?.invoke() }
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        meta.leadingIcon?.let { icon ->
            val resolvedTint = if (icon.tint == Color.Unspecified) colors.textPrimary else icon.tint
            SocialIcon(icon.glyph, resolvedTint, Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.Medium),
                color = colors.textPrimary,
            )
            note?.let { SettingsNote(it) }
        }
        if (meta.count > 0) SettingsCountBadge(meta.count)
        meta.trailing?.let { Text(it, style = WeiboTypography.labelMedium, color = colors.textSecondary) }
        if (meta.leadingIcon == null) {
            SettingsChevron()
        } else {
            meta.leadingIcon.trailingGlyph?.let { SocialIcon(it, colors.textTertiary, Modifier.size(16.dp)) }
        }
    }
}

@Composable
internal fun SettingsCountBadge(
    count: Int,
    modifier: Modifier = Modifier,
) {
    Text(
        count.toString(),
        modifier =
            modifier
                .background(LocalWeiboColors.current.surfaceElevated, RoundedCornerShape(WeiboRadius.capsule))
                .padding(horizontal = WeiboSpacing.small, vertical = WeiboSpacing.xSmall),
        style = WeiboTypography.tabularCaption,
        color = LocalWeiboColors.current.textSecondary,
    )
}

@Composable
internal fun SettingsTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    count: Int? = null,
    trailing: @Composable () -> Unit = {},
) {
    Column(modifier.fillMaxWidth().background(LocalWeiboColors.current.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
        ) {
            SocialIconButton(SocialGlyph.Back, onBack)
            Text(
                title,
                modifier = Modifier.weight(1f).semantics { heading() },
                style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = LocalWeiboColors.current.textPrimary,
            )
            count?.let { SettingsCountBadge(it) }
            trailing()
        }
        WeiboHairlineDivider()
    }
}

@Composable
internal fun WeiboSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        colors =
            SwitchDefaults.colors(
                checkedTrackColor = colors.accent,
                checkedThumbColor = colors.onAccent,
                uncheckedTrackColor = if (colors.isDark) colors.surfaceElevated else colors.surfacePressed,
                uncheckedBorderColor = Color.Transparent,
                uncheckedThumbColor = if (colors.isDark) colors.textSecondary else Color.White,
            ),
    )
}

@Composable
internal fun SettingsChevron() {
    SocialIcon(SocialGlyph.ChevronRight, LocalWeiboColors.current.textTertiary, Modifier.size(16.dp))
}
