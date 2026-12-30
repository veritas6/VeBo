package com.weiboreopen.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.ui.components.InlineFullText
import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.app.ui.components.StatusQuote
import com.weiboreopen.core.Status
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.launch

internal enum class TimelineTextChange { CacheHit, Expand, Collapse }

internal data class TimelineTextKey(
    val ownerId: String,
    val postId: String,
    val editCount: Int,
    val quoteUnavailable: Boolean,
)

private val Status.needsFullText: Boolean get() = details.isLongText && !details.isLongTextExpanded

private fun Status.acceptFullText(candidate: Status?): Status? =
    candidate?.takeIf { it.id == id && it.editCount == editCount && it.details.isLongTextExpanded }

/** One card revision. A cache miss never starts a request, even after a feed invalidation. */
internal class TimelineTextState(
    val expandByDefault: Boolean,
) {
    var expanded by mutableStateOf(expandByDefault)
        private set
    var loading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var fullText by mutableStateOf<Status?>(null)
        private set

    private val canReadCache get() = expanded && fullText == null && !loading && !failed

    suspend fun readCache(
        post: Status,
        read: suspend () -> Status?,
    ): Boolean {
        if (!post.needsFullText || !canReadCache) return false
        val cached = post.acceptFullText(read())
        val accepted = canReadCache && cached != null
        if (accepted) fullText = cached
        return accepted
    }

    private val fullTextLoad = LoadSlot()

    suspend fun toggle(
        post: Status,
        load: suspend () -> Status?,
    ) {
        if (loading) return
        if (!post.needsFullText || fullText != null) {
            expanded = !expanded
            return
        }
        fullTextLoad.run(
            fetch = {
                loading = true
                failed = false
                load()
            },
            finish = { loading = false },
        ) { result ->
            fullText = post.acceptFullText(result)
            failed = fullText == null
            expanded = !failed
        }
    }
}

@Composable
internal fun rememberTimelineCard(
    card: PreparedStatusCard,
    keepPosition: (TimelineTextChange) -> Unit,
): PreparedStatusCard {
    val post = card.post
    val body = rememberTimelineBody(post.id, post, card.item, keepPosition)
    val quote = body.quote
    val original = post.repost
    val displayed =
        if (quote is StatusQuote.Visible && original != null && original.details.isLongText) {
            val text = rememberTimelineBody(post.id, original, quote.status, keepPosition)
            body.copy(
                article = body.article?.takeUnless { it.sameArticle(text.article) },
                linkPreview =
                    body.linkPreview?.takeUnless {
                        it.samePreview(text.linkPreview) || it.url == text.article?.url
                    },
                quote = StatusQuote.Visible(text),
            )
        } else {
            body
        }
    return card.copy(item = displayed)
}

@Composable
private fun rememberTimelineBody(
    ownerId: String,
    post: Status,
    item: StatusCardItem,
    keepPosition: (TimelineTextChange) -> Unit,
): StatusCardItem {
    val app = LocalAppWorkspace.current
    val auto = LocalReaderStyle.current.feedReading.expandFullText
    val revision = TimelineTextKey(ownerId, post.id, post.editCount, post.repost?.isDeleted == true)
    val state =
        remember(app, revision, auto) {
            app.timelineText.get(revision)?.takeIf { it.expandByDefault == auto }
                ?: TimelineTextState(auto).also { app.timelineText.put(revision, it) }
        }
    if (auto && post.needsFullText) {
        ReadCachedText(post, state, keepPosition)
    }
    val scope = rememberCoroutineScope()
    val full = state.fullText?.takeIf { post.needsFullText && state.expanded }
    val parsed = full?.let { key(state) { rememberCardItem(it) } }
    val expanded = state.expanded && (!post.needsFullText || parsed != null)
    val inline =
        InlineFullText(
            expanded = expanded,
            loading = state.loading || (full != null && parsed == null),
            failed = state.failed,
        ) {
            keepPosition(if (expanded) TimelineTextChange.Collapse else TimelineTextChange.Expand)
            scope.launch {
                state.toggle(post) {
                    val result = app.source.request { app.repository.expandedPost(post) }
                    (result as? WeiboResult.Success)?.value
                }
            }
        }
    val displayed = parsed ?: item
    return item.copy(
        spans = displayed.spans,
        article = displayed.article,
        linkPreview = displayed.linkPreview,
        urlCards = displayed.urlCards,
        originalLinkCount = displayed.originalLinkCount,
        quote = displayed.quote,
        isLongText = post.needsFullText,
        inlineText = inline,
    )
}

@Composable
private fun ReadCachedText(
    post: Status,
    state: TimelineTextState,
    keepPosition: (TimelineTextChange) -> Unit,
) {
    val app = LocalAppWorkspace.current
    if (LocalTimelineVisibility.current == TimelineVisibility.Exposed) {
        LaunchedEffect(state) {
            val found = state.readCache(post) { app.source.request { app.repository.cachedExpandedPost(post) } }
            if (found) keepPosition(TimelineTextChange.CacheHit)
        }
    }
}
