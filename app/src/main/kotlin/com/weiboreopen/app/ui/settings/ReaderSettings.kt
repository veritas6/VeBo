package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.MagneticSegmentedControl
import com.weiboreopen.app.design.WeiboDropdownMenu
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.core.AvatarShape
import com.weiboreopen.core.FontScale
import com.weiboreopen.core.LineSpacing
import com.weiboreopen.core.ReaderPreferences
import com.weiboreopen.core.SwipeBackMode
import com.weiboreopen.core.engine.FeedSortOrder

@Composable
internal fun AppearanceSettings(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection("显示模式", modifier) {
        MagneticSegmentedControl(
            labels = listOf("跟随系统", "浅色", "深色"),
            selectedIndex = state.themeMode.ordinal,
            onSelect = { onAction(SettingsAction.ChangeTheme(ThemeMode.entries[it])) },
        )
    }
    AppearanceCustomizationSettings(state.readerPreferences, onAction, modifier)
    LauncherIconSettings(modifier)
}

@Composable
private fun TypographyPreview(
    preferences: ReaderPreferences,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.control)
    val body = WeiboTypography.bodyPrimary
    val fontMultiplier = preferences.fontScale.multiplier
    Column(
        modifier
            .fillMaxWidth()
            .background(colors.surfaceElevated, shape)
            .padding(WeiboSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
    ) {
        Text(
            "把注意力留给内容。\n从上次读到的地方继续。",
            style =
                body.copy(
                    fontSize = body.fontSize * fontMultiplier,
                    lineHeight = body.lineHeight * fontMultiplier * preferences.lineSpacing.multiplier,
                ),
            color = colors.textPrimary,
        )
    }
}

private val SortOrders = listOf(FeedSortOrder.OldestFirst, FeedSortOrder.NewestFirst)

@Composable
internal fun ReadingSettings(
    state: SettingsUiState,
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reader = state.readerPreferences
    SettingsSection("阅读", modifier) {
        PreferenceLabel("正文字号")
        MagneticSegmentedControl(
            labels = FontScale.entries.map { it.label },
            selectedIndex = reader.fontScale.ordinal,
            onSelect = { onAction(SettingsAction.ChangeFontScale(FontScale.entries[it])) },
        )
        PreferenceLabel("行距")
        MagneticSegmentedControl(
            labels = LineSpacing.entries.map { it.label },
            selectedIndex = reader.lineSpacing.ordinal,
            onSelect = { onAction(SettingsAction.ChangeLineSpacing(LineSpacing.entries[it])) },
        )
        TypographyPreview(reader)

        SettingsChoiceRow(
            "默认阅读顺序",
            SocialGlyph.Sort,
            listOf("逆序 · 从旧到新", "正序 · 从新到旧"),
            SortOrders.indexOf(state.defaultSortOrder),
            { onAction(SettingsAction.ChangeSortOrder(SortOrders[it])) },
        )
        WeiboHairlineDivider()
        ReadingSwitch("默认展开全文", reader.feedReading.expandFullText) { enabled ->
            onAction(
                SettingsAction.UpdateReadingPreference {
                    it.copy(feedReading = it.feedReading.copy(expandFullText = enabled))
                },
            )
        }
        SettingsNote("仅展开本地和已缓存长文，未缓存的仍需手动展开。")
        WeiboHairlineDivider()
        NavigationPreferences(reader, onAction)
        WeiboHairlineDivider()
        ReadingSwitch("长按触发点赞", state.readerPreferences.longPressToLike) {
            onAction(SettingsAction.SetLongPressToLike(it))
        }
    }
}

@Composable
private fun NavigationPreferences(
    reader: ReaderPreferences,
    onAction: (SettingsAction) -> Unit,
) {
    Column {
        SettingsChoiceRow(
            "滑动返回",
            SocialGlyph.Back,
            SwipeBackMode.entries.map { it.label },
            reader.feedReading.swipeBack.ordinal,
            { index ->
                onAction(
                    SettingsAction.UpdateReadingPreference {
                        it.copy(feedReading = it.feedReading.copy(swipeBack = SwipeBackMode.entries[index]))
                    },
                )
            },
        )
        SettingsNote("有相邻分页时先切页，到边界再返回上一级。系统返回手势不受影响。")
        WeiboHairlineDivider()
        SettingsChoiceRow(
            "写微博按钮",
            SocialGlyph.Edit,
            listOf("右侧", "左侧", "隐藏"),
            if (reader.hideComposeButton) {
                2
            } else if (reader.fabOnLeft) {
                1
            } else {
                0
            },
            { index ->
                onAction(
                    if (index ==
                        2
                    ) {
                        SettingsAction.SetComposeButtonHidden(true)
                    } else {
                        SettingsAction.SetFabOnLeft(index == 1)
                    },
                )
            },
        )
        WeiboHairlineDivider()
        SettingsChoiceRow(
            "热门入口",
            SocialGlyph.Hot,
            listOf("显示", "隐藏"),
            if (reader.hideHotTab) 1 else 0,
            { onAction(SettingsAction.SetHotTabHidden(it == 1)) },
        )
    }
}

@Composable
private fun SettingsChoiceRow(
    label: String,
    glyph: SocialGlyph,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        val colors = LocalWeiboColors.current
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                open = true
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SocialIcon(glyph, colors.textSecondary)
            Text(label, Modifier.weight(1f), style = WeiboTypography.controlLabel, color = colors.textPrimary)
            Text(options[selected], style = WeiboTypography.caption, color = colors.textSecondary)
            SettingsChevron()
        }
        SettingsOptions(label, options, selected, open, { open = false }) { index ->
            onSelect(index)
            open = false
        }
    }
}

@Composable
internal fun BoxScope.SettingsOptions(
    label: String,
    options: List<String>,
    selected: Int,
    open: Boolean,
    onDismiss: () -> Unit,
    onClick: (Int) -> Unit,
) {
    Box(Modifier.align(Alignment.BottomEnd).size(1.dp).testTag("settings-menu-anchor-$label")) {
        WeiboDropdownMenu(open, onDismiss) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = { Text(if (index == selected) "✓ $option" else option) },
                    onClick = { onClick(index) },
                )
            }
        }
    }
}

@Composable
internal fun PreferenceLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(text, modifier = modifier, style = WeiboTypography.labelMedium, color = LocalWeiboColors.current.textPrimary)
}

@Composable
internal fun AppearanceCustomizationSettings(
    preferences: ReaderPreferences,
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection("头像样式", modifier) {
        MagneticSegmentedControl(
            labels = AvatarShape.entries.map { it.label },
            selectedIndex = preferences.mediaReading.avatarShape.ordinal,
            onSelect = { index ->
                onAction(
                    SettingsAction.UpdateMediaReadingPreferences { it.copy(avatarShape = AvatarShape.entries[index]) },
                )
            },
        )
    }
}
