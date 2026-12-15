package com.weiboreopen.app.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import kotlinx.coroutines.launch

@Composable
internal fun CommentChip(
    modifier: Modifier = Modifier,
    draft: String = "",
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.capsule)
    Box(modifier.clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp), Alignment.CenterStart) {
        Text(
            buildAnnotatedString {
                if (draft.isBlank()) {
                    append("写评论…")
                } else {
                    withStyle(SpanStyle(color = colors.accent)) { append("草稿：") }
                    append(draft)
                }
            },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceElevated, shape)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            color = colors.textSecondary,
            style = WeiboTypography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun QuickReplyComposer(
    statusId: String,
    state: DetailUiState,
    actions: DetailScreenActions,
    content: @Composable ((() -> Unit)?, String) -> Unit,
) {
    var expanded by rememberSaveable(statusId) { mutableStateOf(false) }
    var draft by rememberSaveable(statusId) { mutableStateOf(state.quickReplyDraft?.text.orEmpty()) }
    val scope = rememberCoroutineScope()
    var sending by remember(statusId) { mutableStateOf(false) }
    val persisted = state.quickReplyDraft
    LaunchedEffect(persisted, state.quickReplyReady) {
        if (state.quickReplyReady && !expanded && !sending) draft = persisted?.text.orEmpty()
    }
    val openFull = actions.onQuickReplyExpand
    val submit = actions.onQuickReplySubmit
    val richDraft = persisted.requiresFullReplyEditor()
    if (submit != null && expanded) {
        val send: () -> Unit = send@{
            if (sending) return@send
            sending = true
            scope.launchReply(draft, submit) { outcome ->
                sending = false
                draft = draft.takeUnless { outcome == QuickReplyOutcome.Sent }.orEmpty()
                expanded = outcome == QuickReplyOutcome.Failed
            }
        }
        QuickReplyField(
            draft = draft,
            onChange = {
                draft = it
                actions.onQuickReplyDraftChange(it)
            },
            onSubmit = send.takeUnless { sending }.takeIf { draft.isNotBlank() || richDraft },
            sending = sending,
            onCollapse = { expanded = false },
            onExpand =
                openFull?.let { open ->
                    {
                        expanded = false
                        open()
                    }
                },
        )
    } else {
        val click: (() -> Unit)? =
            when {
                submit == null -> null
                !state.quickReplyReady -> ({})
                richDraft -> openFull
                else -> ({ expanded = true })
            }
        content(click, draft)
    }
}

private fun com.weiboreopen.core.DraftPost?.requiresFullReplyEditor(): Boolean =
    this?.alsoRepost == true || this?.imageUris?.isNotEmpty() == true

private fun kotlinx.coroutines.CoroutineScope.launchReply(
    draft: String,
    submit: suspend (String) -> QuickReplyOutcome,
    complete: (QuickReplyOutcome) -> Unit,
) = launch {
    var outcome = QuickReplyOutcome.Failed
    try {
        outcome = submit(draft.trim())
    } finally {
        complete(outcome)
    }
}

@Composable
private fun QuickReplyField(
    draft: String,
    onChange: (String) -> Unit,
    onSubmit: (() -> Unit)?,
    sending: Boolean,
    onCollapse: () -> Unit,
    onExpand: (() -> Unit)?,
) {
    val focus = remember { FocusRequester() }
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.capsule)
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(focus) {
        focus.requestFocus()
        keyboard?.show()
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.medium, vertical = WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = draft,
            enabled = !sending,
            onValueChange = onChange,
            modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = "评论内容" },
            maxLines = 3,
            textStyle = WeiboTypography.bodySecondary.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSubmit?.invoke() }),
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .background(colors.surfaceElevated, shape)
                        .border(1.dp, colors.accent, shape)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (draft.isEmpty()) Text("写评论…", style = WeiboTypography.labelMedium, color = colors.textSecondary)
                    inner()
                }
            },
        )
        if (onExpand != null) SocialIconButton(SocialGlyph.Expand, onExpand, enabled = !sending)
        SocialIconButton(SocialGlyph.Close, onCollapse, label = "收起", enabled = !sending)
        WeiboButton(if (sending) "发送中" else "发送", { onSubmit?.invoke() }, enabled = onSubmit != null)
    }
}
