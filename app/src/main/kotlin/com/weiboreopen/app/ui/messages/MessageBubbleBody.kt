package com.weiboreopen.app.ui.messages

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.inlineEmoji
import com.weiboreopen.core.DirectMessageEntry
import com.weiboreopen.core.TextSpan

@Composable
internal fun MessageBubbleBody(
    entry: DirectMessageEntry,
    actions: ChatBubbleActions,
    onMenu: (() -> Unit)?,
    hapticsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val textColor = if (entry.fromSelf) colors.onAccent else colors.textPrimary
    val linkColor = if (entry.fromSelf) colors.onAccent else colors.accent
    val single = entry.singleLink
    val onOpen = actions.onOpen
    val layout = remember(entry) { BubbleTextLayout() }
    val interaction =
        if (single != null && onOpen != null) {
            Modifier.combinedClickable(
                onClickLabel = "打开链接",
                onClick = { onOpen(single.url) },
                onLongClick = onMenu,
                onLongClickLabel = "消息操作",
                hapticFeedbackEnabled = hapticsEnabled,
            )
        } else {
            inlineActions(entry, actions, onMenu, hapticsEnabled, layout)
        }
    val images =
        remember(entry, actions.emojis) {
            entry.tokens
                .filter { it.isEmoji }
                .mapNotNull { actions.emojis[it.text] }
                .associate { it.shortcode to inlineEmoji(TextSpan.InlineEmoji(it.shortcode, it.url)) }
        }
    val display = remember(entry, linkColor, images) { entry.bubbleText(linkColor, images.keys) }
    val minimum = WeiboSpacing.minTouchTarget
    Box(
        modifier.sizeIn(minWidth = minimum, minHeight = minimum).then(interaction),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            display,
            Modifier.padding(horizontal = 13.dp, vertical = 12.dp).onPlaced { layout.origin = it.positionInParent() },
            style = WeiboTypography.bodyPrimary,
            color = textColor,
            inlineContent = images,
            onTextLayout = { layout.result = it },
        )
    }
}

private fun DirectMessageEntry.bubbleText(
    linkColor: Color,
    images: Set<String>,
): AnnotatedString =
    buildAnnotatedString {
        val style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)
        singleLink?.let {
            append(it.label)
            addStyle(style, 0, length)
            return@buildAnnotatedString
        }
        val body = displayText.ifBlank { "暂不支持的消息" }
        var cursor = 0
        tokens.forEach { token ->
            append(body.substring(cursor, token.start))
            if (token.text in images) {
                // Keep the full shortcode as alternate text so tap offsets still match the message.
                appendInlineContent(token.text, token.text)
            } else {
                append(token.text)
                if (!token.isEmoji) addStyle(style, token.start, token.end)
            }
            cursor = token.end
        }
        append(body.substring(cursor))
        links.forEach { addStyle(style, it.start, it.end) }
    }

private class BubbleTextLayout {
    var origin = Offset.Zero
    var result: TextLayoutResult? = null

    fun characterAt(point: Offset): Int? {
        val text = result ?: return null
        val local = point - origin
        val caret = text.getOffsetForPosition(local)
        // The trailing half of a glyph can resolve to the caret after it, including the end of a link.
        return (caret downTo caret - 1).firstOrNull {
            it in text.layoutInput.text.indices && text.getBoundingBox(it).contains(local)
        }
    }
}

@Composable
private fun inlineActions(
    entry: DirectMessageEntry,
    actions: ChatBubbleActions,
    menu: (() -> Unit)?,
    haptics: Boolean,
    layout: BubbleTextLayout,
): Modifier {
    val latestActions by rememberUpdatedState(actions)
    val latestMenu by rememberUpdatedState(menu)
    val feedback = LocalHapticFeedback.current
    val hold: ((Offset) -> Unit)? =
        menu?.let {
            {
                if (haptics) feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                latestMenu?.invoke()
            }
        }
    return Modifier
        .semantics(mergeDescendants = true) {
            if (menu != null) {
                onLongClick("消息操作") {
                    menu()
                    true
                }
            }
            customActions =
                buildList {
                    actions.onOpen?.let { open ->
                        entry.links.forEachIndexed { index, link ->
                            add(
                                CustomAccessibilityAction("打开第 ${index + 1} 个链接 · ${link.label}") {
                                    open(link.url)
                                    true
                                },
                            )
                        }
                    }
                    actions.onReference?.let { open ->
                        entry.tokens.filterNot { it.isEmoji }.forEach { token ->
                            add(
                                CustomAccessibilityAction("打开 ${token.text}") {
                                    open(token.text)
                                    true
                                },
                            )
                        }
                    }
                }
        }.pointerInput(entry, hold != null, haptics) {
            detectTapGestures(
                onLongPress = hold,
                onTap = { point ->
                    val index = layout.characterAt(point) ?: return@detectTapGestures
                    val link = entry.links.firstOrNull { index in it.start until it.end }
                    if (link != null) {
                        latestActions.onOpen?.invoke(link.url)
                    } else {
                        val token = entry.tokens.firstOrNull { !it.isEmoji && index in it.start until it.end }
                        if (token != null) latestActions.onReference?.invoke(token.text)
                    }
                },
            )
        }
}
