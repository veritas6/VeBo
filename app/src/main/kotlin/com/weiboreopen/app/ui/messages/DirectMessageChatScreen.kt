package com.weiboreopen.app.ui.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import com.weiboreopen.app.design.PressMenuState
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboDropdownMenu
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboPressMenu
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.CapsuleInputDecoration
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.core.Author
import com.weiboreopen.core.DirectMessageEntry
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.Emoji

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
    emojis: Map<String, Emoji> = emptyMap(),
    onReference: ((String) -> Unit)? = null,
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
                        onOpenWebMessages = onOpenWebMessages,
                    ),
                actions = ChatBubbleActions(onCopyMessage, onDeleteMessage, onOpenLink, emojis, onReference),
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
    val onOpenWebMessages: (() -> Unit)? = null,
)

internal data class ChatBubbleActions(
    val onCopy: ((String) -> Unit)? = null,
    val onDelete: ((DirectMessageEntry) -> Unit)? = null,
    val onOpen: ((String) -> Unit)? = null,
    val emojis: Map<String, Emoji> = emptyMap(),
    val onReference: ((String) -> Unit)? = null,
    val onWeb: (() -> Unit)? = null,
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
        val latest = messages.lastOrNull()
        val nearBottom = scroll.firstVisibleItemIndex <= 1
        val followLatest = latest != null && (latest.fromSelf || nearBottom)
        if (history.sentRefreshFailed || followLatest) {
            scroll.scrollToItem(0)
        }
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
                    ChatHistoryFeedback(history, bubbleMax, actions)
                }
            }
            items(messages.asReversed(), key = { "entry:${it.id}" }, contentType = { "chat-bubble" }) { entry ->
                ChatBubble(entry, bubbleMax, actions)
            }
        }
    }
}

@Composable
private fun ChatHistoryFeedback(
    history: ChatHistoryState,
    bubbleMax: Dp,
    actions: ChatBubbleActions,
) {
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
            summary != null -> {
                val entry =
                    remember(summary) {
                        DirectMessageEntry("summary", summary.peer.id, summary.lastText, summary.updatedAt, false)
                    }
                Text(
                    "未返回更多历史记录",
                    Modifier.padding(bottom = 8.dp),
                    style = WeiboTypography.caption,
                    color = LocalWeiboColors.current.textSecondary,
                )
                ChatBubble(entry, bubbleMax, actions.copy(onDelete = null, onWeb = history.onOpenWebMessages))
            }
            else -> WeiboEmptyState("还没有聊天记录，打个招呼吧。")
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
    val hasActions = actions.onCopy != null || actions.onDelete != null || actions.onWeb != null
    val menu = remember(entry.id) { PressMenuState() }
    var confirmDelete by remember(entry.id) { mutableStateOf(false) }
    val shape = chatBubbleShape(entry.fromSelf)
    Column(
        modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalAlignment = if (entry.fromSelf) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MessageTime(entry.createdAt, Modifier.align(Alignment.CenterHorizontally))
        Box(if (hasActions) menu.pressObserver else Modifier) {
            MessageBubbleBody(
                entry = entry,
                actions = actions,
                onMenu = if (hasActions) menu::open else null,
                hapticsEnabled = hapticsEnabled,
                modifier =
                    Modifier
                        .widthIn(max = maxWidth)
                        .clip(shape)
                        .background(if (entry.fromSelf) colors.accent else colors.surfaceElevated, shape),
            )
            if (hasActions) {
                ChatBubbleMenu(
                    menu = menu,
                    confirmDelete = confirmDelete,
                    actions = actions,
                    entry = entry,
                    onRequestDelete = {
                        menu.dismiss()
                        confirmDelete = true
                    },
                    onDismissDelete = { confirmDelete = false },
                )
            }
        }
    }
}

@Composable
private fun BoxScope.ChatBubbleMenu(
    menu: PressMenuState,
    confirmDelete: Boolean,
    actions: ChatBubbleActions,
    entry: DirectMessageEntry,
    onRequestDelete: () -> Unit,
    onDismissDelete: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    WeiboPressMenu(menu) {
        actions.onCopy?.let { onCopy ->
            DropdownMenuItem(
                text = { Text("复制") },
                onClick = {
                    menu.dismiss()
                    onCopy(entry.text)
                },
            )
        }
        actions.onWeb?.let { openWeb ->
            DropdownMenuItem(
                text = { Text("网页版查看") },
                onClick = {
                    menu.dismiss()
                    openWeb()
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

private fun Modifier.sendOnEnter(send: () -> Unit): Modifier =
    onPreviewKeyEvent { event ->
        when (event.key) {
            Key.Enter, Key.NumPadEnter -> {
                if (event.type == KeyEventType.KeyUp) send()
                true
            }
            else -> false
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
        val inputModifier = if (enterSends) Modifier.sendOnEnter(send) else Modifier
        // Keep the saved scroller orientation local to the input mode.
        key(enterSends) {
            val interaction = remember { MutableInteractionSource() }
            BasicTextField(
                interactionSource = interaction,
                value = draft,
                onValueChange = onChange,
                modifier = Modifier.weight(1f).then(inputModifier).semantics { contentDescription = "私信内容" },
                singleLine = enterSends,
                maxLines = if (enterSends) 1 else 4,
                keyboardOptions = KeyboardOptions(imeAction = if (enterSends) ImeAction.Send else ImeAction.Default),
                keyboardActions = if (enterSends) KeyboardActions(onSend = { send() }) else KeyboardActions.Default,
                textStyle = WeiboTypography.bodyPrimary.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                decorationBox = { inner ->
                    CapsuleInputDecoration(
                        interaction,
                        "写私信…".takeIf { draft.isEmpty() },
                        multiline = !enterSends,
                        field = inner,
                    )
                },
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
