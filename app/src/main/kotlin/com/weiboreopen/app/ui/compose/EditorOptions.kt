package com.weiboreopen.app.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.ContentDeclaration
import com.weiboreopen.core.PostVisibility

@Composable
internal fun ComposeTopicDialog(
    onDismiss: () -> Unit,
    onInsert: (String) -> Unit,
) {
    var topic by rememberSaveable { mutableStateOf("") }
    val token = topicToken(topic)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加话题") },
        text = {
            OutlinedTextField(
                value = topic,
                onValueChange = { topic = it },
                label = { Text("话题名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { WeiboButton("插入话题", { token?.let(onInsert) }, enabled = token != null) },
        dismissButton = { WeiboButton("取消", onDismiss, variant = WeiboButtonVariant.Ghost) },
        titleContentColor = LocalWeiboColors.current.textPrimary,
        containerColor = LocalWeiboColors.current.surface,
    )
}

internal fun topicToken(value: String): String? {
    val topic = value.trim().trim('#').trim()
    return topic.takeIf(String::isNotBlank)?.takeUnless { text -> text.any { it in "#\n\r" } }?.let { "#$it#" }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorBottomPanel(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = LocalWeiboColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = WeiboRadius.sheet, topEnd = WeiboRadius.sheet),
    ) {
        WeiboAdaptiveContainer {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.large).padding(bottom = WeiboSpacing.large),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), color = colors.textPrimary, style = WeiboTypography.titleMedium)
                    SocialIconButton(SocialGlyph.Close, onDismiss, label = "关闭")
                }
                Column(Modifier.verticalScroll(rememberScrollState())) { content() }
            }
        }
    }
}

@Composable
internal fun ComposeAudienceDialog(
    selected: PostVisibility?,
    onDismiss: () -> Unit,
    onSelect: (PostVisibility) -> Unit,
) {
    EditorBottomPanel("阅读权限", onDismiss) {
        Column(Modifier.selectableGroup()) {
            for (visibility in PostVisibility.entries) {
                EditorRadioRow(visibility.label, selected == visibility) { onSelect(visibility) }
            }
        }
    }
}

@Composable
internal fun ComposeDeclarationPanel(
    selected: ContentDeclaration,
    warning: Boolean,
    onDismiss: () -> Unit,
    onSelect: (ContentDeclaration, Boolean) -> Unit,
) {
    var pending by rememberSaveable(selected) { mutableStateOf(selected) }
    var pendingWarning by rememberSaveable(warning) { mutableStateOf(warning) }
    EditorBottomPanel("内容声明", onDismiss) {
        val colors = LocalWeiboColors.current
        Text(
            "仅保存在本机草稿中，当前版本不支持提交声明或发布视频。",
            color = colors.textSecondary,
            style = WeiboTypography.bodySecondary,
        )
        Text(
            "主声明（视频需选择）",
            Modifier.padding(top = WeiboSpacing.large),
            color = colors.textSecondary,
            style = WeiboTypography.labelMedium,
        )
        Column(Modifier.selectableGroup()) {
            for (choice in ContentDeclaration.entries) {
                if (choice != ContentDeclaration.Unrecognized &&
                    (choice != ContentDeclaration.Unselected || selected != ContentDeclaration.Unrecognized)
                ) {
                    EditorRadioRow(choice.declarationLabel, pending == choice) { pending = choice }
                }
            }
        }
        Text(
            "可选提醒",
            Modifier.padding(top = WeiboSpacing.large),
            color = colors.textSecondary,
            style = WeiboTypography.labelMedium,
        )
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = WeiboSpacing.minTouchTarget)
                .toggleable(value = pendingWarning, role = Role.Checkbox) { pendingWarning = it },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "内容可能引人不适，请谨慎观看",
                Modifier.weight(1f),
                color = colors.textPrimary,
                style = WeiboTypography.bodyPrimary,
            )
            Checkbox(checked = pendingWarning, onCheckedChange = null)
        }
        WeiboButton(
            "确定",
            { onSelect(pending, pendingWarning) },
            modifier = Modifier.fillMaxWidth().padding(top = WeiboSpacing.large),
            enabled = pending != ContentDeclaration.Unrecognized,
        )
    }
}

internal val ContentDeclaration.declarationLabel: String
    get() =
        when (this) {
            ContentDeclaration.Unselected -> "清除选择（未选）"
            ContentDeclaration.NoLabel -> "内容无需标注"
            ContentDeclaration.Reposted -> "内容为转载"
            ContentDeclaration.AiGenerated -> "含AI生成内容"
            ContentDeclaration.Fictional -> "含虚构演绎内容"
            ContentDeclaration.PersonalOpinion -> "个人观点，仅供参考"
            ContentDeclaration.Marketing -> "内容含营销信息"
            ContentDeclaration.Unrecognized -> "声明待重新选择"
        }

internal val ContentDeclaration.declarationBadge: String
    get() =
        when (this) {
            ContentDeclaration.Unselected -> "内容声明"
            ContentDeclaration.NoLabel -> "无需标注"
            ContentDeclaration.Reposted -> "转载声明"
            ContentDeclaration.AiGenerated -> "AI 内容声明"
            ContentDeclaration.Fictional -> "虚构演绎"
            ContentDeclaration.PersonalOpinion -> "个人观点"
            ContentDeclaration.Marketing -> "营销信息"
            ContentDeclaration.Unrecognized -> "声明待确认"
        }

@Composable
private fun EditorRadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(WeiboRadius.control))
            .background(if (selected) colors.accentSurface else Color.Transparent)
            .heightIn(min = WeiboSpacing.minTouchTarget)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.weight(1f),
            color = if (selected) colors.accent else colors.textPrimary,
            style =
                WeiboTypography.bodyPrimary.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
        )
        if (selected) SocialIcon(SocialGlyph.Check, colors.accent, Modifier.size(18.dp))
    }
}
