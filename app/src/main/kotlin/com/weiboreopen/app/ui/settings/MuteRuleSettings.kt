package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.MagneticSegmentedControl
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboHapticType
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.rememberWeiboHaptics
import com.weiboreopen.app.design.trailingFooterItem
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleType

private val RuleCategoryLabels = RuleCategory.entries.map(RuleCategory::label)
private val RuleEditorHeight = 48.dp

internal fun LazyListScope.muteRuleSettings(
    state: SettingsUiState,
    category: RuleCategory,
    onSelect: (RuleCategory) -> Unit,
    onAction: (SettingsAction) -> Unit,
    onDelete: (MuteRule) -> Unit,
) {
    val rules = state.muteRules.filter { it.type in category.types }
    item(key = "mute-rule-management", contentType = "rule-management") {
        MuteRuleManagement(state, category, onSelect, onAction)
    }
    if (rules.isEmpty()) {
        item(key = "mute-rule-empty", contentType = "note") {
            SettingsNote(category.emptyMessage, Modifier.padding(horizontal = WeiboSpacing.listHorizontal))
        }
    }
    items(rules, key = { "mute-rule:${it.id}" }, contentType = { "mute-rule" }) { rule ->
        MuteRuleRow(rule, onAction, onDelete)
    }
    trailingFooterItem("mute-rule-note", empty = rules.isEmpty(), contentType = "note") {
        SettingsFootnote("规则仅在本地生效，无需会员。")
    }
}

@Composable
private fun MuteRuleManagement(
    state: SettingsUiState,
    category: RuleCategory,
    onSelect: (RuleCategory) -> Unit,
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    var userTypeIndex by rememberSaveable { mutableIntStateOf(0) }
    val type = if (category == RuleCategory.User) category.types[userTypeIndex] else category.types.first()
    Column(
        modifier
            .fillMaxWidth()
            .background(LocalWeiboColors.current.surface),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
        ) {
            MagneticSegmentedControl(
                RuleCategoryLabels,
                category.ordinal,
                onSelect = { onSelect(RuleCategory.entries[it]) },
                scrollable = true,
            )
            if (category == RuleCategory.User) {
                MagneticSegmentedControl(listOf("按昵称添加", "按 ID 添加"), userTypeIndex, onSelect = { userTypeIndex = it })
            }
            MuteRuleEditor(state, type, onAction)
        }
        WeiboHairlineDivider()
    }
}

@Composable
private fun MuteRuleEditor(
    state: SettingsUiState,
    type: MuteRuleType,
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draft by rememberSaveable(type) { mutableStateOf("") }
    val error = draft.takeIf(String::isNotBlank)?.let { state.muteRuleInputError(type, it) }
    val pattern = normalizeMuteRulePattern(type, draft)?.takeIf { error == null }
    val add = {
        if (pattern != null) {
            onAction(SettingsAction.AddMuteRule(type, pattern))
            draft = ""
        }
    }
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MuteRuleInput(draft, { draft = it }, type, error != null, add, Modifier.weight(1f))
        WeiboButton(
            "添加",
            add,
            Modifier.heightIn(min = RuleEditorHeight),
            WeiboButtonVariant.Tonal,
            enabled = pattern != null,
        )
    }
    if (error != null) {
        Text(error, style = WeiboTypography.caption, color = LocalWeiboColors.current.danger)
    }
}

@Composable
private fun MuteRuleInput(
    text: String,
    onChange: (String) -> Unit,
    type: MuteRuleType,
    hasError: Boolean,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val outline =
        when {
            hasError -> colors.danger
            focused -> colors.accent
            else -> null
        }
    val shape = RoundedCornerShape(WeiboRadius.control)
    BasicTextField(
        value = text,
        onValueChange = onChange,
        modifier = modifier.semantics { contentDescription = type.inputLabel },
        textStyle = WeiboTypography.bodySecondary.copy(color = colors.textPrimary),
        singleLine = true,
        interactionSource = interaction,
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions =
            KeyboardOptions(
                keyboardType = if (type in NumericRuleTypes) KeyboardType.Number else KeyboardType.Text,
                imeAction = ImeAction.Done,
            ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        decorationBox = { field ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = RuleEditorHeight)
                    .background(colors.surfaceElevated, shape)
                    .then(if (outline != null) Modifier.border(1.dp, outline, shape) else Modifier)
                    .padding(horizontal = WeiboSpacing.medium),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) {
                    Text(type.inputLabel, style = WeiboTypography.bodySecondary, color = colors.textTertiary)
                }
                field()
            }
        },
    )
}

private val NumericRuleTypes = setOf(MuteRuleType.USER_ID, MuteRuleType.BLOCKED_USER)

private val RuleCategory.emptyMessage: String
    get() =
        when (this) {
            RuleCategory.Keyword -> "还没有关键词规则，可添加不想看到的词语。"
            RuleCategory.User -> "还没有用户规则，可按昵称或用户 ID 屏蔽。"
            RuleCategory.Topic -> "还没有话题规则，可添加不感兴趣的话题。"
            RuleCategory.Source -> "还没有来源规则，可添加不想看到的客户端来源。"
            RuleCategory.BlockedUser -> "本机黑名单为空，可添加数字用户 ID；不会修改微博账号黑名单。"
        }

private val MuteRuleType.inputLabel: String
    get() =
        when (this) {
            MuteRuleType.KEYWORD -> "关键词"
            MuteRuleType.USER_NAME -> "微博昵称"
            MuteRuleType.USER_ID -> "用户 ID"
            MuteRuleType.TOPIC -> "话题名称"
            MuteRuleType.SOURCE -> "客户端来源"
            MuteRuleType.BLOCKED_USER -> "本机黑名单用户 ID"
        }

@Composable
private fun MuteRuleRow(
    rule: MuteRule,
    onAction: (SettingsAction) -> Unit,
    onDelete: (MuteRule) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val haptics = rememberWeiboHaptics()
    Column(modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
        ) {
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text(rule.pattern, style = WeiboTypography.bodyPrimary, color = colors.textPrimary)
                if (rule.type == MuteRuleType.USER_ID || rule.type == MuteRuleType.USER_NAME) {
                    Text(rule.type.inputLabel, style = WeiboTypography.caption, color = colors.textSecondary)
                }
            }
            WeiboSwitch(
                checked = rule.enabled,
                onCheckedChange = { onAction(SettingsAction.SetMuteRuleEnabled(rule.id, it)) },
                modifier =
                    Modifier.semantics {
                        contentDescription = "屏蔽规则 ${rule.pattern}"
                        stateDescription = if (rule.enabled) "已开启" else "已关闭"
                    },
            )
            WeiboButton(
                label = "删除",
                onClick = {
                    haptics.perform(WeiboHapticType.DestructiveConfirm)
                    onDelete(rule)
                },
                modifier =
                    Modifier.heightIn(min = RuleEditorHeight).semantics {
                        contentDescription =
                            "删除屏蔽规则 ${rule.pattern}"
                    },
                variant = WeiboButtonVariant.Ghost,
            )
        }
        WeiboHairlineDivider()
    }
}
