package com.weiboreopen.app.ui.compose

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.SyncDialogSystemBars
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.CapsuleInputDecoration
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.app.ui.components.WeiboSingleLineText
import com.weiboreopen.core.Emoji
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The owner stores drafts keyed by [ComposeMode] and may discard the stored draft on submission success. */
@Suppress("LongParameterList") // Public options are individually defaulted for source compatibility.
@Composable
fun ComposeSheet(
    state: ComposeUiState,
    actions: ComposeSheetActions,
    modifier: Modifier = Modifier,
    emojiCatalog: List<Emoji> = emptyList(),
    recentEmoji: List<String> = emptyList(),
    mentionSuggestions: List<String> = emptyList(),
    importPickedImages: (suspend (List<Uri>) -> PickedImagesResult)? = null,
    importPickedVideo: (suspend (Uri) -> PickedVideoResult?)? = null,
) {
    var editor by
        rememberSaveable(state.mode, state.draftId, stateSaver = TextFieldValue.Saver) {
            val cursor = if (state.initialCursorAtStart) 0 else state.text.length
            mutableStateOf(TextFieldValue(state.text, TextRange(cursor)))
        }
    var importingImages by remember { mutableStateOf(false) }
    var importWarning by remember { mutableStateOf<String?>(null) }
    val frozen = state.isSubmitting || importingImages
    val close = { if (!frozen) actions.onDismiss() }
    Dialog(
        onDismissRequest = close,
        properties = editorDialogProperties(frozen),
    ) {
        SyncDialogSystemBars(darkBackground = LocalWeiboColors.current.isDark)
        val inputFocus = rememberDraftInputFocus(actions)
        WeiboAdaptiveContainer(
            modifier =
                modifier
                    .fillMaxSize()
                    .background(LocalWeiboColors.current.surface)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .imePadding(),
        ) {
            Column(Modifier.fillMaxSize()) {
                ComposeHeader(
                    state = state,
                    frozen = frozen,
                    importingImages = importingImages,
                    close = close,
                    submit = actions.onSubmit,
                    onOpenDraftBox = inputFocus.openDraftBox,
                )
                WeiboHairlineDivider()
                ComposeEditor(
                    state = state,
                    editor = editor,
                    onEditorChange = { editor = it },
                    inputFocus = inputFocus,
                    actions = actions,
                    emojiCatalog = emojiCatalog,
                    recentEmoji = recentEmoji,
                    mentionSuggestions = mentionSuggestions,
                    frozen = frozen,
                    importWarning = importWarning,
                    importPickedImages = importPickedImages,
                    importPickedVideo = importPickedVideo,
                    onImportingChanged = { importingImages = it },
                    onImportWarningChanged = { importWarning = it },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private fun editorDialogProperties(frozen: Boolean) =
    DialogProperties(
        dismissOnBackPress = !frozen,
        dismissOnClickOutside = false,
        usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false,
    )

private data class DraftInputFocus(
    val modifier: Modifier,
    val openDraftBox: (() -> Unit)?,
)

@Composable
private fun rememberDraftInputFocus(actions: ComposeSheetActions): DraftInputFocus {
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val window = LocalWindowInfo.current
    val restored by rememberUpdatedState(actions.onDraftInputRestored)
    LaunchedEffect(actions.restoreDraftInput, window) {
        if (actions.restoreDraftInput) {
            snapshotFlow { window.isWindowFocused }.first { it }
            focus.requestFocus()
            keyboard?.show()
            restored()
        }
    }
    return DraftInputFocus(
        modifier = Modifier.focusRequester(focus).onFocusChanged { focused = it.isFocused },
        openDraftBox = actions.onOpenDraftBox?.let { open -> { open(focused && ime.getBottom(density) > 0) } },
    )
}

@Suppress("LongParameterList")
@Composable
private fun ComposeHeader(
    state: ComposeUiState,
    frozen: Boolean,
    importingImages: Boolean,
    close: () -> Unit,
    submit: () -> Unit,
    onOpenDraftBox: (() -> Unit)?,
) {
    val colors = LocalWeiboColors.current
    val newPost = state.mode == ComposeMode.NewPost
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(colors.surface)
                .heightIn(min = 56.dp)
                .padding(start = WeiboSpacing.xSmall, end = WeiboSpacing.medium),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SocialIconButton(SocialGlyph.Back, close, label = "取消", enabled = !frozen, tint = colors.textPrimary)
        WeiboSingleLineText(
            state.mode.title(),
            modifier = Modifier.weight(1f),
            color = colors.textPrimary,
            style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        )
        if (newPost && onOpenDraftBox != null) {
            WeiboButton(
                "草稿箱",
                onOpenDraftBox,
                Modifier.heightIn(min = WeiboSpacing.minTouchTarget),
                WeiboButtonVariant.Ghost,
                enabled = !frozen,
            )
        }
        val label =
            when {
                importingImages -> "导入中…"
                state.isSubmitting -> "发送中…"
                newPost -> "发布"
                else -> "发送"
            }
        val enabled = state.canSubmit && !frozen
        ComposePublishAction(label, submit, enabled)
    }
}

@Composable
private fun ComposePublishAction(
    label: String,
    submit: () -> Unit,
    enabled: Boolean,
) {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.capsule)
    Box(
        modifier =
            Modifier
                .heightIn(min = WeiboSpacing.minTouchTarget)
                .widthIn(min = WeiboSpacing.minTouchTarget)
                .clip(shape)
                .clickable(enabled = enabled, role = Role.Button, onClick = submit),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            modifier =
                Modifier
                    .background(
                        if (enabled) colors.accent else colors.surfaceElevated,
                        shape,
                    ).padding(horizontal = WeiboSpacing.medium, vertical = WeiboSpacing.small),
            color = if (enabled) colors.onAccent else colors.textSecondary,
            style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

@Suppress("LongParameterList") // Bundles editor state, picker importer, and panel callbacks.
@Composable
private fun ComposeEditor(
    state: ComposeUiState,
    editor: TextFieldValue,
    onEditorChange: (TextFieldValue) -> Unit,
    inputFocus: DraftInputFocus,
    actions: ComposeSheetActions,
    emojiCatalog: List<Emoji>,
    recentEmoji: List<String>,
    mentionSuggestions: List<String>,
    frozen: Boolean,
    importWarning: String?,
    importPickedImages: (suspend (List<Uri>) -> PickedImagesResult)?,
    importPickedVideo: (suspend (Uri) -> PickedVideoResult?)?,
    onImportingChanged: (Boolean) -> Unit,
    onImportWarningChanged: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val onStateChange = actions.onStateChange
    val value = if (editor.text == state.text) editor else TextFieldValue(state.text, TextRange(state.text.length))
    val undo = remember(state.mode, state.draftId) { EditorUndoState() }
    SideEffect { undo.invalidate(state.text) }
    val insert: (String, Boolean) -> Unit = { token, emoji ->
        val updated = insertAtSelection(state, value.selection, token, emoji)
        if (updated != null) {
            undo.record(state.mode, value, updated.field.text)
            onEditorChange(updated.field)
            onStateChange(updated.draft)
            if (emoji) actions.onEmojiUsed(token)
        }
    }
    Column(modifier.fillMaxWidth()) {
        ComposeTarget(state.mode)
        (state.error ?: importWarning)?.let { ComposeErrorBanner(it) }
        state.unsupportedPublishReason?.let { ComposeErrorBanner(it) }
        ComposeTextInput(value, state.mode, frozen, inputFocus.modifier.weight(1f)) { updated ->
            if (!frozen) {
                undo.invalidate(updated.text)
                onEditorChange(updated)
                if (updated.text != state.text) onStateChange(state.editText(updated.text))
            }
        }
        ComposeInsertionUndo(undo, state, frozen, onEditorChange, onStateChange)
        ComposeImageGrid(
            state.imageUris,
            frozen,
            onMove = { from, to -> onStateChange(state.moveImage(from, to)) },
        ) {
            onImportWarningChanged(null)
            onStateChange(state.removeImage(it))
        }
        state.videoUri?.let { uri ->
            ComposeVideoAttachment(uri, state.videoDisplayName, frozen) { onStateChange(state.setVideo(null)) }
        }
        ComposeVisibilityControl(state, frozen, actions)
        ComposePostingOption(state, frozen, onStateChange)
        ComposeEditorTools(
            state = state,
            frozen = frozen,
            actions = actions,
            emojiCatalog = emojiCatalog,
            recentEmoji = recentEmoji,
            mentionSuggestions = mentionSuggestions,
            importPickedImages = importPickedImages,
            importPickedVideo = importPickedVideo,
            onImportingChanged = onImportingChanged,
            onImportWarningChanged = onImportWarningChanged,
            insert = insert,
        )
    }
}

@Composable
internal fun ComposeVisibilityControl(
    state: ComposeUiState,
    frozen: Boolean,
    actions: ComposeSheetActions,
) {
    if (state.mode != ComposeMode.NewPost) return
    var showVisibility by rememberSaveable { mutableStateOf(false) }
    var showDeclaration by rememberSaveable(state.draftId) { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.large),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ComposeOptionChip(
            state.visibility?.label ?: "选择阅读权限",
            frozen,
            modifier = Modifier.weight(1f, fill = false),
            onClick = {
                keyboard?.hide()
                showVisibility = true
            },
        )
        ComposeOptionChip(
            state.declaration.declarationBadge + if (state.contentWarning) " · 提醒" else "",
            frozen,
            {
                keyboard?.hide()
                showDeclaration = true
            },
            Modifier.weight(1f, fill = false),
        )
    }
    if (showVisibility && !frozen) {
        ComposeAudienceDialog(
            state.visibility,
            { showVisibility = false },
            {
                showVisibility = false
                actions.onStateChange(state.setVisibility(it))
            },
        )
    }
    if (showDeclaration && !frozen) {
        ComposeDeclarationPanel(
            state.declaration,
            state.contentWarning,
            { showDeclaration = false },
        ) { value, warning ->
            actions.onStateChange(state.setDeclaration(value, warning))
            showDeclaration = false
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ComposeEditorTools(
    state: ComposeUiState,
    frozen: Boolean,
    actions: ComposeSheetActions,
    emojiCatalog: List<Emoji>,
    recentEmoji: List<String>,
    mentionSuggestions: List<String>,
    importPickedImages: (suspend (List<Uri>) -> PickedImagesResult)?,
    importPickedVideo: (suspend (Uri) -> PickedVideoResult?)?,
    onImportingChanged: (Boolean) -> Unit,
    onImportWarningChanged: (String?) -> Unit,
    insert: (String, Boolean) -> Unit,
) {
    var panel by rememberSaveable(state.mode) { mutableStateOf<EditorToolPanel?>(null) }
    val picker =
        rememberDraftImagePicker(
            state = state,
            frozen = frozen,
            importPickedImages = importPickedImages,
            onImportingChanged = onImportingChanged,
            onImportWarningChanged = onImportWarningChanged,
            onChange = actions.onStateChange,
        )
    val videoPicker =
        rememberDraftVideoPicker(
            state,
            frozen,
            importPickedVideo,
            actions.onStateChange,
            onImportingChanged,
            onImportWarningChanged,
        )
    val keyboard = LocalSoftwareKeyboardController.current
    val togglePanel: (EditorToolPanel) -> Unit = {
        panel = if (panel == it) null else it
        if (panel != null) keyboard?.hide()
    }
    Column {
        ComposeToolBar(
            state = state,
            frozen = frozen,
            emojiOpen = panel == EditorToolPanel.Emoji,
            actions =
                ComposeTools(
                    onPick = picker,
                    onEmoji = { togglePanel(EditorToolPanel.Emoji) },
                    onTopic = { togglePanel(EditorToolPanel.Topic) },
                    onVideo = {
                        videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    },
                    onMention = {
                        if (mentionSuggestions.isEmpty()) insert("@", false) else togglePanel(EditorToolPanel.Mention)
                    },
                ),
        )
        panel?.let {
            ComposeToolPanelContent(
                it,
                frozen,
                emojiCatalog,
                recentEmoji,
                mentionSuggestions,
                insert,
            ) { next -> panel = next }
        }
    }
}

private enum class EditorToolPanel {
    Emoji,
    Mention,
    Topic,
}

@Suppress("LongParameterList")
@Composable
private fun ComposeToolPanelContent(
    panel: EditorToolPanel,
    frozen: Boolean,
    emojiCatalog: List<Emoji>,
    recentEmoji: List<String>,
    mentionSuggestions: List<String>,
    insert: (String, Boolean) -> Unit,
    onPanel: (EditorToolPanel?) -> Unit,
) {
    if (frozen) return
    val close = { onPanel(null) }
    when (panel) {
        EditorToolPanel.Emoji -> ComposeEmojiPanel(emojiCatalog, recentEmoji, frozen) { insert(it, true) }
        EditorToolPanel.Mention ->
            ComposeMentionStrip(mentionSuggestions, frozen) {
                insert("@$it ", false)
                close()
            }
        EditorToolPanel.Topic ->
            ComposeTopicDialog(close) {
                insert(it, false)
                close()
            }
    }
}

@Suppress("LongParameterList")
@Composable
private fun rememberDraftVideoPicker(
    state: ComposeUiState,
    frozen: Boolean,
    importer: (suspend (Uri) -> PickedVideoResult?)?,
    onChange: (ComposeUiState) -> Unit,
    onImportingChanged: (Boolean) -> Unit,
    onImportWarningChanged: (String?) -> Unit,
): androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest> {
    val scope = rememberCoroutineScope()
    val currentState by rememberUpdatedState(state)
    val currentFrozen by rememberUpdatedState(frozen)
    val currentImporter by rememberUpdatedState(importer)
    val currentOnChange by rememberUpdatedState(onChange)
    val owner = state.draftId
    return rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !currentFrozen && currentState.draftId == owner) {
            val copy = currentImporter
            if (copy == null) {
                onImportWarningChanged("暂时无法导入视频")
            } else {
                onImportingChanged(true)
                onImportWarningChanged(null)
                scope.launch {
                    try {
                        val saved = copy(uri)
                        if (saved == null) {
                            onImportWarningChanged("视频导入失败，原草稿已保留")
                        } else if (!currentState.isSubmitting && currentState.draftId == owner) {
                            currentOnChange(currentState.setVideo(saved.uri, saved.displayName))
                        }
                    } finally {
                        onImportingChanged(false)
                    }
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun rememberDraftImagePicker(
    state: ComposeUiState,
    frozen: Boolean,
    importPickedImages: (suspend (List<Uri>) -> PickedImagesResult)?,
    onImportingChanged: (Boolean) -> Unit,
    onImportWarningChanged: (String?) -> Unit,
    onChange: (ComposeUiState) -> Unit,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val currentState by rememberUpdatedState(state)
    val currentFrozen by rememberUpdatedState(frozen)
    val currentImporter by rememberUpdatedState(importPickedImages)
    val currentOnChange by rememberUpdatedState(onChange)
    val owner = state.draftId
    val handlePickedImages: (List<Uri>) -> Unit = { uris ->
        if (!currentFrozen && currentState.draftId == owner && uris.isNotEmpty()) {
            val importer = currentImporter
            if (importer != null) {
                onImportingChanged(true)
                onImportWarningChanged(null)
                scope.launch {
                    try {
                        val limit = currentState.imageLimit
                        val remaining = (limit - currentState.imageUris.size).coerceAtLeast(0)
                        val selected = uris.take(remaining)
                        val truncated = (uris.size - selected.size).coerceAtLeast(0)
                        val result = importer(selected)
                        if (!currentState.isSubmitting && currentState.draftId == owner && result.uris.isNotEmpty()) {
                            currentOnChange(currentState.addImages(result.uris))
                        }
                        val warning =
                            buildList {
                                if (result.failedCount > 0) {
                                    add("有 ${result.failedCount} 张图片导入失败，请重新选择或检查后发布")
                                }
                                if (truncated > 0) {
                                    add("最多支持 $limit 张图片，已忽略超出上限的 $truncated 张")
                                }
                            }.joinToString("；").ifEmpty { null }
                        if (warning != null) onImportWarningChanged(warning)
                    } finally {
                        onImportingChanged(false)
                    }
                }
            } else {
                currentOnChange(currentState.addImages(uris.map(Uri::toString)))
            }
        }
    }
    return rememberImageSelectionLauncher(state.imageLimit, handlePickedImages)
}

@Composable
private fun rememberImageSelectionLauncher(
    imageLimit: Int,
    onPick: (List<Uri>) -> Unit,
): () -> Unit {
    val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    return when {
        imageLimit > 1 -> {
            val picker =
                rememberLauncherForActivityResult(
                    ActivityResultContracts.PickMultipleVisualMedia(imageLimit),
                    onPick,
                )
            ({ picker.launch(request) })
        }
        imageLimit == 1 -> {
            val picker =
                rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                    onPick(listOfNotNull(uri))
                }
            ({ picker.launch(request) })
        }
        else -> ({})
    }
}

private data class EditorInsertionUndo(
    val before: TextFieldValue,
    val afterText: String,
)

/** A single editor-session snapshot; no attachment, audience or draft metadata is stored. */
private class EditorUndoState {
    private var snapshot by mutableStateOf<EditorInsertionUndo?>(null)

    fun record(
        mode: ComposeMode,
        before: TextFieldValue,
        afterText: String,
    ) {
        if (mode == ComposeMode.NewPost && before.text != afterText) {
            snapshot = EditorInsertionUndo(before.copy(composition = null), afterText)
        }
    }

    fun invalidate(text: String) {
        if (snapshot?.afterText != text) snapshot = null
    }

    fun available(text: String): EditorInsertionUndo? = snapshot?.takeIf { it.afterText == text }

    fun consume(expected: EditorInsertionUndo): TextFieldValue? {
        if (snapshot !== expected) return null
        snapshot = null
        return expected.before
    }
}

@Composable
private fun ComposeInsertionUndo(
    undo: EditorUndoState,
    state: ComposeUiState,
    frozen: Boolean,
    onEditorChange: (TextFieldValue) -> Unit,
    onStateChange: (ComposeUiState) -> Unit,
) {
    val available = undo.available(state.text) ?: return
    Box(
        Modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.small),
        contentAlignment = Alignment.CenterEnd,
    ) {
        WeiboButton(
            "撤销插入",
            onClick = {
                if (!frozen) {
                    undo.consume(available)?.let { restored ->
                        onEditorChange(restored)
                        onStateChange(state.editText(restored.text))
                    }
                }
            },
            variant = WeiboButtonVariant.Ghost,
            enabled = !frozen,
        )
    }
}

private data class EditorInsertion(
    val draft: ComposeUiState,
    val field: TextFieldValue,
)

private fun insertAtSelection(
    state: ComposeUiState,
    selection: TextRange,
    token: String,
    emoji: Boolean,
): EditorInsertion? {
    val range = state.insertionRange(selection.start, selection.end)
    val updated =
        if (emoji) {
            state.insertEmoji(token, range.start, range.end)
        } else {
            state.insertText(token, range.start, range.end)
        }
    if (updated === state) return null
    return EditorInsertion(updated, TextFieldValue(updated.text, TextRange(range.start + token.length)))
}

@Composable
private fun ComposeErrorBanner(message: String) {
    val colors = LocalWeiboColors.current
    Text(
        message,
        modifier =
            Modifier
                .fillMaxWidth()
                .background(colors.surfaceElevated)
                .padding(horizontal = WeiboSpacing.large, vertical = WeiboSpacing.small)
                .semantics { liveRegion = LiveRegionMode.Polite },
        color = colors.danger,
        style = WeiboTypography.bodySecondary,
    )
}

@Composable
private fun ComposeTarget(mode: ComposeMode) {
    val target =
        when (mode) {
            ComposeMode.NewPost -> null
            is ComposeMode.Repost -> mode.targetSummary
            is ComposeMode.Comment -> mode.targetSummary
            is ComposeMode.Reply -> "回复 @${mode.replyToUser}"
        }
    if (!target.isNullOrBlank()) {
        Text(
            target,
            modifier = Modifier.fillMaxWidth().background(LocalWeiboColors.current.surface).padding(WeiboSpacing.large),
            color = LocalWeiboColors.current.textSecondary,
            style = WeiboTypography.bodySecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ComposeTextInput(
    value: TextFieldValue,
    mode: ComposeMode,
    frozen: Boolean,
    modifier: Modifier = Modifier,
    onChange: (TextFieldValue) -> Unit,
) {
    val colors = LocalWeiboColors.current
    val interaction = remember { MutableInteractionSource() }
    BasicTextField(
        value = value,
        interactionSource = interaction,
        onValueChange = onChange,
        modifier = modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.large, vertical = WeiboSpacing.medium),
        readOnly = frozen,
        enabled = !frozen,
        textStyle = WeiboTypography.bodyPrimary.copy(color = colors.textPrimary),
        cursorBrush = SolidColor(colors.accent),
        decorationBox = { field ->
            CapsuleInputDecoration(interaction, mode.placeholder().takeIf { value.text.isEmpty() }, field = field)
        },
    )
}

private fun ComposeMode.title(): String =
    when (this) {
        ComposeMode.NewPost -> "写微博"
        is ComposeMode.Repost -> "转发微博"
        is ComposeMode.Comment -> "写评论"
        is ComposeMode.Reply -> "回复评论"
    }

private fun ComposeMode.placeholder(): String =
    when (this) {
        ComposeMode.NewPost -> "分享新鲜事…"
        is ComposeMode.Repost -> "说说转发的想法…"
        is ComposeMode.Comment -> "写评论…"
        is ComposeMode.Reply -> "写回复…"
    }
