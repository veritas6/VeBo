package com.weiboreopen.app.ui.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboDropdownMenu
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.core.Author
import com.weiboreopen.core.DirectMessageEntry
import com.weiboreopen.core.DirectMessageThread

@Suppress("LongParameterList") // Public screen contract exposes independent state and callbacks.
@Composable
fun DirectMessageChatScreen(
    peer: Author,
    messages: List<DirectMessageEntry>,
    loading: Boolean,
    sending: Boolean,
    sentCount: Int,
    error: String?,
    readError: String?,
    onRetry: (() -> Unit)?,
    onSend: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    sentRefreshFailed: Boolean = false,
    fallbackSummary: DirectMessageThread? = null,
    onDeleteMessage: ((DirectMessageEntry) -> Unit)? = null,
    onDeleteThread: (() -> Unit)? = null,
    onCopyMessage: ((String) -> Unit)? = null,
    onOpenLink: ((String) -> Unit)? = null,
    onOpenWebMessages: (() -> Unit)? = null,
) {
    var draft by rememberSaveable(peer.id) { mutableStateOf("") }
    var submitted by rememberSaveable(peer.id) { mutableStateOf<String?>(null) }
    var observedSentCount by remember(peer.id) { mutableStateOf(sentCount) }
    LaunchedEffect(sentCount) {
        if (observedSentCount != sentCount) {
            observedSentCount = sentCount
            if (draft.trim() == submitted) draft = ""
            submitted = null
        }
    }
    val colors = LocalWeiboColors.current
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(colors.surface).imePadding()) {
        Column(Modifier.fillMaxSize()) {
            MessageHeader(peer.name, SocialGlyph.Back, onBack) {
                if (onDeleteThread != null) {
                    ChatThreadMoreMenu(peer.name, onDeleteThread)
                }
            }
            ChatMessages(
                messages = messages,
                history =
                    ChatHistoryState(
                        loading = loading,
                        readError = readError,
                        sentRefreshFailed = sentRefreshFailed,
                        onRetry = onRetry,
                        fallbackSummary = fallbackSummary,
                        onOpenLink = onOpenLink,
                        onOpenWebMessages = onOpenWebMessages,
                        onCopySummary = onCopyMessage,
                    ),
                actions = ChatBubbleActions(onCopyMessage, onDeleteMessage),
                modifier = Modifier.weight(1f),
            )
            error?.let {
                Text(
                    it,
                    Modifier.padding(16.dp),
                    color = colors.danger,
                    style = WeiboTypography.bodySecondary,
                )
            }
            ChatInput(draft, { draft = it }, sending, {
                submitted = draft.trim()
                onSend(draft.trim())
            })
        }
    }
}

private data class ChatHistoryState(
    val loading: Boolean,
    val readError: String?,
    val sentRefreshFailed: Boolean,
    val onRetry: (() -> Unit)?,
    val fallbackSummary: DirectMessageThread? = null,
    val onOpenLink: ((String) -> Unit)? = null,
    val onOpenWebMessages: (() -> Unit)? = null,
    val onCopySummary: ((String) -> Unit)? = null,
)

private data class ChatBubbleActions(
    val onCopy: ((String) -> Unit)? = null,
    val onDelete: ((DirectMessageEntry) -> Unit)? = null,
)

@Composable
private fun ChatThreadMoreMenu(
    peerName: String,
    onDeleteThread: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Box {
        HeaderIcon(SocialGlyph.More, { menuOpen = true })
        WeiboDropdownMenu(menuOpen, { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text("删除会话", color = colors.danger) },
                onClick = {
                    menuOpen = false
                    confirmDelete = true
                },
            )
        }
        if (confirmDelete) {
            WeiboDestructiveDialog(
                title = "删除私信会话？",
                description = "将删除与 $peerName 的会话及消息记录，删除后无法恢复。",
                label = "删除会话",
                onDismiss = { confirmDelete = false },
                onConfirm = {
                    confirmDelete = false
                    onDeleteThread()
                },
            )
        }
    }
}

@Composable
private fun ChatMessages(
    messages: List<DirectMessageEntry>,
    history: ChatHistoryState,
    actions: ChatBubbleActions,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberLazyListState()
    LaunchedEffect(messages.lastOrNull()?.id, history.sentRefreshFailed) {
        if (messages.isNotEmpty() || history.sentRefreshFailed) scroll.scrollToItem(0)
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val bubbleMax = maxWidth * CHAT_BUBBLE_WIDTH
        LazyColumn(
            Modifier.fillMaxSize(),
            state = scroll,
            reverseLayout = true,
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
        ) {
            if (messages.isEmpty() || history.readError != null) {
                item(key = "feedback", contentType = "feedback") {
                    ChatHistoryFeedback(history)
                }
            }
            items(messages.asReversed(), key = { "entry:${it.id}" }, contentType = { "chat-bubble" }) { entry ->
                ChatBubble(entry, bubbleMax, actions)
            }
        }
    }
}

@Composable
private fun ChatHistoryFeedback(history: ChatHistoryState) {
    val summary = history.fallbackSummary?.takeIf { it.lastText.isNotBlank() }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (history.sentRefreshFailed) {
            Text(
                "私信已发送，但暂时无法刷新会话；请勿重复发送",
                Modifier.padding(horizontal = 16.dp),
                color = LocalWeiboColors.current.danger,
                textAlign = TextAlign.Center,
                style = WeiboTypography.bodySecondary,
            )
        }
        when {
            history.loading -> WeiboLoadingSkeleton(label = "正在加载私信")
            history.readError != null ->
                WeiboErrorState(
                    history.readError,
                    { history.onRetry?.invoke() },
                    retryAllowed = history.onRetry != null,
                )
            summary != null -> ChatFallbackSummaryCard(summary, history)
            else -> WeiboEmptyState("还没有聊天记录，打个招呼吧。")
        }
    }
}

private val SummaryUrlPattern = Regex("https?://[^\\s\\u4e00-\\u9fff<>\"')）\\]]+")

internal fun extractDirectSummaryUrl(text: String): String? =
    SummaryUrlPattern
        .find(text)
        ?.value
        ?.trimEnd('.', ',', ';', ':', '!', '?', '。', '，', '；', '：', '！', '？')
        ?.replaceFirst("http://", "https://", ignoreCase = true)
        ?.takeIf { it.startsWith("https://", ignoreCase = true) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatFallbackSummaryCard(
    summary: DirectMessageThread,
    history: ChatHistoryState,
) {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.panel)
    val linkUrl = remember(summary.lastText) { extractDirectSummaryUrl(summary.lastText) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MessageTime(summary.updatedAt)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surfaceElevated, shape)
                .border(0.5.dp, colors.borderSubtle, shape)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("最新消息摘要", style = WeiboTypography.caption, color = colors.textSecondary)
            Text(summary.lastText, style = WeiboTypography.bodyPrimary, color = colors.textPrimary)
            Text(
                "网页私信接口未返回该官方或服务会话的完整历史记录，以上为列表中的最新一条摘要。",
                style = WeiboTypography.bodySecondary,
                color = colors.textSecondary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val onOpenLink = history.onOpenLink
                if (linkUrl != null && onOpenLink != null) {
                    WeiboButton(
                        label = "打开链接",
                        onClick = { onOpenLink(linkUrl) },
                        variant = WeiboButtonVariant.Primary,
                    )
                }
                history.onOpenWebMessages?.let { openWeb ->
                    WeiboButton(
                        label = "网页版查看",
                        onClick = openWeb,
                        variant = WeiboButtonVariant.Tonal,
                    )
                }
                history.onCopySummary?.let { copy ->
                    WeiboButton(
                        label = "复制摘要",
                        onClick = { copy(summary.lastText) },
                        variant = WeiboButtonVariant.Ghost,
                    )
                }
            }
        }
    }
}

private const val CHAT_BUBBLE_WIDTH = 0.82f

private fun chatBubbleShape(fromSelf: Boolean): RoundedCornerShape =
    RoundedCornerShape(
        topStart = if (fromSelf) 16.dp else 4.dp,
        topEnd = if (fromSelf) 4.dp else 16.dp,
        bottomStart = 16.dp,
        bottomEnd = 16.dp,
    )

@Composable
private fun ChatBubble(
    entry: DirectMessageEntry,
    maxWidth: Dp,
    actions: ChatBubbleActions,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val hapticsEnabled = LocalReaderStyle.current.mediaReading.hapticsEnabled
    val hasActions = actions.onCopy != null || actions.onDelete != null
    var menuOpen by remember(entry.id) { mutableStateOf(false) }
    var confirmDelete by remember(entry.id) { mutableStateOf(false) }
    val shape = chatBubbleShape(entry.fromSelf)
    Column(
        modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalAlignment = if (entry.fromSelf) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MessageTime(entry.createdAt, Modifier.align(Alignment.CenterHorizontally))
        Box {
            val interaction =
                if (hasActions) {
                    Modifier.combinedClickable(
                        onClick = {},
                        onLongClick = { menuOpen = true },
                        onLongClickLabel = "消息操作",
                        hapticFeedbackEnabled = hapticsEnabled,
                    )
                } else {
                    Modifier
                }
            Text(
                entry.text,
                Modifier
                    .widthIn(max = maxWidth)
                    .clip(shape)
                    .background(if (entry.fromSelf) colors.accent else colors.surfaceElevated, shape)
                    .then(interaction)
                    .padding(horizontal = 13.dp, vertical = 9.dp),
                style = WeiboTypography.bodyPrimary,
                color = if (entry.fromSelf) colors.onAccent else colors.textPrimary,
            )
            if (hasActions) {
                ChatBubbleMenu(
                    menuOpen = menuOpen,
                    confirmDelete = confirmDelete,
                    actions = actions,
                    entry = entry,
                    onMenuDismiss = { menuOpen = false },
                    onRequestDelete = {
                        menuOpen = false
                        confirmDelete = true
                    },
                    onDismissDelete = { confirmDelete = false },
                )
            }
        }
    }
}

@Suppress("LongParameterList") // Coordinates popup menu and destructive confirmation for a single bubble.
@Composable
private fun ChatBubbleMenu(
    menuOpen: Boolean,
    confirmDelete: Boolean,
    actions: ChatBubbleActions,
    entry: DirectMessageEntry,
    onMenuDismiss: () -> Unit,
    onRequestDelete: () -> Unit,
    onDismissDelete: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    WeiboDropdownMenu(menuOpen, onMenuDismiss) {
        actions.onCopy?.let { onCopy ->
            DropdownMenuItem(
                text = { Text("复制") },
                onClick = {
                    onMenuDismiss()
                    onCopy(entry.text)
                },
            )
        }
        actions.onDelete?.let {
            DropdownMenuItem(
                text = { Text("删除消息", color = colors.danger) },
                onClick = onRequestDelete,
            )
        }
    }
    val onDelete = actions.onDelete
    if (confirmDelete && onDelete != null) {
        WeiboDestructiveDialog(
            title = "删除这条私信？",
            description = "删除后将无法恢复这条消息。",
            label = "删除",
            onDismiss = onDismissDelete,
            onConfirm = {
                onDismissDelete()
                onDelete(entry)
            },
        )
    }
}

@Composable
private fun ChatInput(
    draft: String,
    onChange: (String) -> Unit,
    sending: Boolean,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    WeiboHairlineDivider(color = colors.borderSubtle)
    Row(
        modifier
            .fillMaxWidth()
            .background(colors.surface)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        val enterSends = LocalReaderStyle.current.mediaReading.directMessageEnterSends
        val canSend = !sending && draft.isNotBlank()
        val send = { if (canSend) onSend() }
        val inputModifier =
            if (enterSends) {
                Modifier.onPreviewKeyEvent { event ->
                    if (event.key == Key.Enter || event.key == Key.NumPadEnter) {
                        if (event.type == KeyEventType.KeyUp) send()
                        true
                    } else {
                        false
                    }
                }
            } else {
                Modifier
            }
        // Keep the saved scroller orientation local to the input mode.
        key(enterSends) {
            BasicTextField(
                value = draft,
                onValueChange = onChange,
                modifier = Modifier.weight(1f).then(inputModifier).semantics { contentDescription = "私信内容" },
                singleLine = enterSends,
                maxLines = if (enterSends) 1 else 4,
                keyboardOptions = KeyboardOptions(imeAction = if (enterSends) ImeAction.Send else ImeAction.Default),
                keyboardActions = if (enterSends) KeyboardActions(onSend = { send() }) else KeyboardActions.Default,
                textStyle = WeiboTypography.bodyPrimary.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                decorationBox = { inner -> ChatInputDecoration(draft.isEmpty(), inner) },
            )
        }
        Button(
            onClick = send,
            modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 76.dp),
            shape = RoundedCornerShape(WeiboRadius.capsule),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                    disabledContainerColor = colors.surfaceElevated,
                    disabledContentColor = colors.textSecondary,
                ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            enabled = canSend,
        ) {
            Text(if (sending) "发送中" else "发送", style = WeiboTypography.labelMedium)
        }
    }
}

@Composable
private fun ChatInputDecoration(
    empty: Boolean,
    inner: @Composable () -> Unit,
) {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.capsule)
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(colors.surfaceElevated, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (empty) Text("写私信…", style = WeiboTypography.bodyPrimary, color = colors.textSecondary)
        inner()
    }
}
