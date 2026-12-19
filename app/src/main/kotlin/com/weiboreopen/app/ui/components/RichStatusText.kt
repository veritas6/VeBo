package com.weiboreopen.app.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.scaledBodyPrimary
import com.weiboreopen.core.TextSpan

internal val LocalReadingSelectionEnabled = compositionLocalOf { false }

@Composable
internal fun ReadingSelectionContainer(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (LocalReadingSelectionEnabled.current) {
        SelectionContainer(modifier, content = content)
    } else {
        Box(modifier) { content() }
    }
}

@Composable
fun RichStatusText(
    spans: List<TextSpan>,
    actions: RichTextActions,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalReaderStyle.current.scaledBodyPrimary().copy(color = LocalWeiboColors.current.textPrimary),
    maxLines: Int = Int.MAX_VALUE,
    onTextLayout: (TextLayoutResult) -> Unit = {},
) {
    val colors = LocalWeiboColors.current
    val currentActions = rememberUpdatedState(actions)
    val touchGate = remember { RichLinkTouchGate() }
    val annotated =
        remember(spans, colors.accent) {
            annotateStatus(spans, colors.accent, currentActions) { touchGate.allowsClick }
        }
    val inline = remember(spans) { inlineStatusContent(spans) }
    val hasLinks = remember(annotated) { annotated.getLinkAnnotations(0, annotated.length).isNotEmpty() }
    val selectable = LocalReadingSelectionEnabled.current
    val touches = if (hasLinks || !selectable) modifier.observeLinkTouches(touchGate, selectable) else modifier
    ReadingSelectionContainer(touches) {
        Text(
            text = annotated,
            style = style,
            inlineContent = inline,
            overflow = TextOverflow.Ellipsis,
            maxLines = maxLines,
            onTextLayout = onTextLayout,
        )
    }
}

internal class RichLinkTouchGate {
    var allowsClick = true
}

// Compose's inline link target can overlap neighboring glyphs. Observe the same
// pointer stream before its click handler; do not consume events used by selection.
internal fun Modifier.observeLinkTouches(
    gate: RichLinkTouchGate,
    selectable: Boolean,
): Modifier =
    pointerInput(gate, selectable) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.type != PointerType.Touch) return@awaitEachGesture
            val timeout = viewConfiguration.longPressTimeoutMillis
            val slop = viewConfiguration.touchSlop
            var moved = false
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null || (change.position - down.position).getDistance() > slop) moved = true
                    val held = change != null && change.uptimeMillis - down.uptimeMillis >= timeout
                    if (moved || held || event.changes.count { it.pressed } > 1) gate.allowsClick = false
                    val finished = event.changes.none { it.pressed }
                    if (finished) {
                        // In lists a held release is neither a text selection nor a click on the parent post.
                        if (!selectable && held && !moved) change?.consume()
                        awaitPointerEvent(PointerEventPass.Final)
                    }
                } while (!finished)
            } finally {
                // Keyboard and accessibility actions outside the pointer dispatch remain valid.
                gate.allowsClick = true
            }
        }
    }

internal fun annotateStatus(
    spans: List<TextSpan>,
    accent: Color,
    actions: State<RichTextActions>,
    allowsLinkClick: () -> Boolean,
): AnnotatedString =
    buildAnnotatedString {
        val underline = SpanStyle(textDecoration = TextDecoration.Underline)
        val linkStyles =
            TextLinkStyles(
                style = SpanStyle(color = accent, fontWeight = FontWeight.Medium),
                focusedStyle = underline,
                hoveredStyle = underline,
            )
        val urlStyles = TextLinkStyles(style = underline.copy(color = accent))
        spans.forEachIndexed { index, span ->
            when (span) {
                is TextSpan.Plain -> append(span.text)
                is TextSpan.InlineEmoji -> appendInlineContent(index.toString(), span.text)
                is TextSpan.Accent -> {
                    val styles = if (span.target == null && span.text.isWebLink()) urlStyles else linkStyles
                    appendAccent(span, index.toString(), styles, actions, allowsLinkClick)
                }
            }
        }
    }

private fun AnnotatedString.Builder.appendAccent(
    span: TextSpan.Accent,
    id: String,
    styles: TextLinkStyles,
    actions: State<RichTextActions>,
    allowsLinkClick: () -> Boolean,
) {
    val text = span.text
    val target = span.target
    when {
        target != null -> {
            val link =
                LinkAnnotation.Clickable("url-$id", styles) {
                    if (allowsLinkClick()) actions.value.onUrlClick(target)
                }
            withLink(link) { append(text) }
        }
        text.startsWith('#') && text.endsWith('#') -> {
            val link =
                LinkAnnotation.Clickable("topic-$id", styles) {
                    if (allowsLinkClick()) actions.value.onTopicClick(text)
                }
            withLink(link) { append(text) }
        }
        text.startsWith('@') -> {
            val link =
                LinkAnnotation.Clickable(
                    "user-$id",
                    styles,
                ) {
                    if (allowsLinkClick()) actions.value.onUserClick(text.removePrefix("@"))
                }
            withLink(link) { append(text) }
        }
        text.isWebLink() -> {
            val link =
                LinkAnnotation.Clickable("url-$id", styles) {
                    if (allowsLinkClick()) actions.value.onUrlClick(text)
                }
            withLink(link) { append(text) }
        }
        else -> append(text)
    }
}

private fun inlineStatusContent(spans: List<TextSpan>): Map<String, InlineTextContent> =
    buildMap {
        spans.forEachIndexed { index, span ->
            when (span) {
                is TextSpan.InlineEmoji -> put(index.toString(), inlineEmoji(span))
                is TextSpan.Accent -> Unit
                is TextSpan.Plain -> Unit
            }
        }
    }

private fun String.isWebLink(): Boolean = startsWith("https://") || startsWith("http://")

internal fun inlineEmoji(span: TextSpan.InlineEmoji): InlineTextContent =
    InlineTextContent(Placeholder(18.sp, 18.sp, PlaceholderVerticalAlign.TextCenter)) {
        AsyncImage(model = span.url, contentDescription = span.text, modifier = Modifier.fillMaxSize())
    }

@Immutable
data class RichTextActions(
    val onTopicClick: (String) -> Unit,
    val onUserClick: (String) -> Unit,
    val onUrlClick: (String) -> Unit,
)
