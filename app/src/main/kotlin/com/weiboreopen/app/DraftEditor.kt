package com.weiboreopen.app

import android.database.sqlite.SQLiteException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.app.ui.compose.MAX_POST_IMAGES
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.PostVisibility
import com.weiboreopen.core.RichText
import com.weiboreopen.core.Status
import com.weiboreopen.core.WeiboComposer
import com.weiboreopen.core.WeiboWriteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID

private const val MAX_TARGET_SUMMARY = 140

internal class DraftEditor(
    private val scope: CoroutineScope,
    private val composer: WeiboComposer,
    private val onReleaseAttachments: (removedUris: List<String>, remainingUris: Set<String>) -> Unit = { _, _ -> },
) {
    private val mutable = MutableStateFlow<ComposeUiState?>(null)
    val state = mutable.asStateFlow()
    private val storage = Mutex()
    private var loadJob: Job? = null
    private val saveJobs = mutableMapOf<String, Job>()
    private val audienceWrites = mutableMapOf<String, Job>()
    private val deletingDrafts = mutableSetOf<String>()
    var publishedCount by mutableIntStateOf(0)
        private set
    var commentCount by mutableIntStateOf(0)
        private set

    fun open(
        mode: ComposeMode,
        fresh: Boolean = false,
        draftId: String = mode.draftId,
        initialText: String = "",
        cursorAtStart: Boolean = false,
    ) {
        if (fresh && mode == ComposeMode.NewPost) {
            if (state.value == null) {
                loadJob?.cancel()
                mutable.value = newPostDraft()
            }
        } else {
            openFromDraft(mode, draftId, initialText, cursorAtStart)
        }
    }

    /** Save the current draft before replacing it; returning from the box requires no replacement. */
    suspend fun switchFromDraftBox(draft: DraftPost?) {
        val current = state.value ?: return
        if (current.isSubmitting || draft?.id == current.effectiveDraftId || draft?.id in deletingDrafts) return
        saveJobs.remove(current.effectiveDraftId)?.cancelAndJoin()
        audienceWrites[current.effectiveDraftId]?.join()
        val selectedId = draft?.id
        if (selectedId != null && selectedId != current.effectiveDraftId) awaitDraftWrites(selectedId)
        storage.withLock {
            if (mutable.value !== current || selectedId in deletingDrafts) return@withLock
            try {
                persist(current)
                val stored = selectedId?.let { composer.readDraft(it) }
                mutable.value =
                    if (selectedId == null) {
                        newPostDraft()
                    } else {
                        stored?.toComposeState(restoreMode(stored)) ?: current
                    }
            } catch (_: SQLiteException) {
                mutable.value = current.copy(error = "草稿未保存，请重试")
            } catch (_: IOException) {
                mutable.value = current.copy(error = "草稿未保存，请重试")
            }
        }
    }

    fun saveQuickComment(
        mode: ComposeMode.Comment,
        text: String,
    ) {
        save(
            ComposeUiState(mode = mode, text = text, draftId = quickCommentDraftId(mode.statusId)),
            delayed = false,
            textOnly = true,
        )
    }

    suspend fun awaitQuickComment(statusId: String) {
        saveJobs[quickCommentDraftId(statusId)]?.join()
    }

    private fun openFromDraft(
        mode: ComposeMode,
        id: String,
        initialText: String = "",
        cursorAtStart: Boolean = false,
    ) {
        if (state.value != null || loadJob?.isActive == true || id in deletingDrafts) return
        loadJob =
            scope.launch {
                awaitDraftWrites(id)
                storage.withLock {
                    if (id in deletingDrafts || state.value != null) return@withLock
                    val draft = composer.readDraft(id)
                    mutable.value =
                        draft?.toComposeState(mode)
                            ?: ComposeUiState(
                                mode = mode,
                                text = initialText,
                                draftId = id.takeIf { it != mode.draftId },
                                initialCursorAtStart = cursorAtStart && initialText.isNotEmpty(),
                            )
                }
            }
    }

    suspend fun openDraft(id: String) {
        if (state.value != null || id in deletingDrafts) return
        loadJob?.cancel()
        val job =
            scope.launch {
                awaitDraftWrites(id)
                storage.withLock {
                    if (id in deletingDrafts || state.value != null) return@withLock
                    val stored = composer.readDraft(id)
                    if (stored != null) mutable.value = stored.toComposeState(restoreMode(stored))
                }
            }
        loadJob = job
        job.join()
    }

    private suspend fun restoreMode(draft: DraftPost): ComposeMode {
        val mode = draft.toComposeMode()
        return if (mode is ComposeMode.Repost && draft.repostTargetSummary == null) {
            mode.copy(targetSummary = composer.cachedStatus(mode.statusId)?.targetSummary().orEmpty())
        } else {
            mode
        }
    }

    private suspend fun awaitDraftWrites(id: String) {
        audienceWrites[id]?.join()
        saveJobs[id]?.join()
    }

    /** The confirmed IDs are fixed before waiting; neither a live editor nor unrelated later drafts are deleted. */
    suspend fun deleteSavedDrafts(ids: Set<String>): Int {
        val active = state.value?.effectiveDraftId
        val selected = ids.filterTo(mutableSetOf()) { it != active && deletingDrafts.add(it) }
        try {
            selected.forEach { awaitDraftWrites(it) }
            return storage.withLock { removeSavedDrafts(selected) }
        } finally {
            deletingDrafts.removeAll(selected)
        }
    }

    private suspend fun removeSavedDrafts(ids: Set<String>): Int {
        val active = state.value
        val targets = composer.observeDrafts().first().filter { it.id in ids && it.id != active?.effectiveDraftId }
        targets.forEach { composer.deleteDraft(it.id) }
        val remaining = composer.observeDrafts().first().flatMapTo(mutableSetOf()) { it.attachmentUris }
        remaining.addAll(state.value?.attachmentUris.orEmpty())
        onReleaseAttachments(targets.flatMap { it.attachmentUris }, remaining)
        return targets.size
    }

    /** Atomically claims a live queued share by ID, persists the draft to Room, and opens the editor under lock. */
    suspend fun openPersistedShare(
        shareId: String,
        claim: suspend () -> ClaimedShare?,
    ): ClaimedShare? =
        storage.withLock {
            if (state.value != null || loadJob?.isActive == true) return@withLock null
            val claimed = claim() ?: return@withLock null
            val images =
                claimed.imageUris
                    .filter(String::isNotBlank)
                    .distinct()
                    .take(MAX_POST_IMAGES)
            val draftId = "share:$shareId"
            val initial =
                ComposeUiState(
                    mode = ComposeMode.NewPost,
                    text = claimed.text,
                    imageUris = images,
                    draftId = draftId,
                )
            persist(initial)
            mutable.value = initial
            claimed
        }

    fun update(updated: ComposeUiState) {
        val current = state.value ?: return
        if (!current.acceptsUpdate(updated)) return
        val removed = current.attachmentUris.filterNot { it in updated.attachmentUris }
        val optionsChanged =
            current.visibility != updated.visibility ||
                current.declaration != updated.declaration ||
                current.contentWarning != updated.contentWarning
        mutable.value = updated
        save(
            updated,
            delayed = updated.hasDraft && removed.isEmpty() && !optionsChanged,
            preserveAudience = optionsChanged,
            removedUris = removed,
        )
    }

    fun close(persistDraft: Boolean = true) {
        val current = state.value ?: return
        if (persistDraft) {
            if (current.isSubmitting) return
            save(current, delayed = false)
        }
        mutable.value = null
    }

    fun submit(send: suspend (ComposeUiState) -> String?) {
        val request = state.value?.beginSubmission() ?: return
        mutable.value = request
        saveJobs.remove(request.effectiveDraftId)?.cancel()
        scope.launch {
            val failure =
                try {
                    audienceWrites[request.effectiveDraftId]?.join()
                    storage.withLock { persist(request) }
                    send(request)
                } catch (_: TimeoutCancellationException) {
                    "发送超时，草稿已保留"
                } catch (_: IOException) {
                    "发送失败，请重试"
                } catch (_: SecurityException) {
                    "无法读取所选图片，草稿已保留"
                }
            if (failure != null) {
                mutable.value = request.submissionFailed(failure)
            } else {
                when (request.mode) {
                    ComposeMode.NewPost, is ComposeMode.Repost -> publishedCount++
                    is ComposeMode.Comment, is ComposeMode.Reply -> commentCount++
                }
                if (request.attachmentUris.isNotEmpty()) {
                    val remaining = composer.observeDrafts().first().flatMapTo(mutableSetOf()) { it.attachmentUris }
                    onReleaseAttachments(request.attachmentUris, remaining)
                }
                mutable.value = null
            }
        }
    }

    private fun save(
        state: ComposeUiState,
        delayed: Boolean,
        removedUris: List<String> = emptyList(),
        preserveAudience: Boolean = false,
        textOnly: Boolean = false,
    ) {
        val key = state.effectiveDraftId
        saveJobs.remove(key)?.cancel()
        val previousAudience = audienceWrites[key]
        val job =
            scope.launch {
                previousAudience?.join()
                if (delayed) delay(DRAFT_SAVE_DELAY_MS)
                storage.withLock { persist(if (textOnly) mergeQuickCommentText(state) else state) }
                if (removedUris.isNotEmpty()) {
                    val remaining = composer.observeDrafts().first().flatMapTo(mutableSetOf()) { it.attachmentUris }
                    onReleaseAttachments(removedUris, remaining)
                }
            }
        if (preserveAudience) {
            audienceWrites[key] = job
        } else {
            saveJobs[key] = job
        }
    }

    private suspend fun mergeQuickCommentText(state: ComposeUiState): ComposeUiState =
        composer
            .readDraft(state.effectiveDraftId)
            ?.toComposeState(state.mode)
            ?.editText(state.text) ?: state

    private suspend fun persist(state: ComposeUiState) {
        if (state.hasDraft) {
            composer.saveDraft(state.toDraft())
        } else {
            composer.deleteDraft(state.effectiveDraftId)
        }
    }

    private companion object {
        const val DRAFT_SAVE_DELAY_MS = 350L
    }
}

internal fun quickCommentDraftId(statusId: String): String = "quick-comment:$statusId"

internal fun commentRepostDraftId(
    statusId: String,
    commentId: String,
): String = "repost-comment:$statusId:$commentId"

internal fun DraftEditor.openNewPost() = open(ComposeMode.NewPost, fresh = true)

internal fun DraftEditor.openQuickComment(mode: ComposeMode.Comment) =
    open(mode, draftId = quickCommentDraftId(mode.statusId))

internal fun DraftEditor.openCommentRepost(
    mode: ComposeMode.Repost,
    commentId: String,
    initialText: String,
) = open(
    mode = mode,
    draftId = commentRepostDraftId(mode.statusId, commentId),
    initialText = initialText,
    cursorAtStart = true,
)

internal suspend fun WeiboComposer.createCommentFromDraft(
    state: ComposeUiState,
    uploadImage: suspend (String) -> WeiboWriteResult,
): WeiboWriteResult {
    val mode = state.mode
    if (mode !is ComposeMode.Comment || state.imageUris.size > state.imageLimit) return WeiboWriteResult(false)
    val upload = state.imageUris.singleOrNull()?.let { uploadImage(it) }
    return if (upload != null && (!upload.success || upload.id.isNullOrBlank())) {
        upload.copy(success = false)
    } else {
        createComment(mode.statusId, state.text, state.alsoRepost, state.effectiveDraftId, picId = upload?.id)
    }
}

private fun newPostDraft() = ComposeUiState(mode = ComposeMode.NewPost, draftId = "publish:${UUID.randomUUID()}")

private fun ComposeUiState.acceptsUpdate(updated: ComposeUiState): Boolean =
    effectiveDraftId == updated.effectiveDraftId && mode == updated.mode && !isSubmitting && this != updated

private val ComposeMode.draftId: String
    get() =
        when (this) {
            ComposeMode.NewPost -> "publish"
            is ComposeMode.Comment -> "comment:$statusId"
            is ComposeMode.Reply -> "reply:$statusId:$commentId"
            is ComposeMode.Repost -> "repost:$statusId"
        }

internal val ComposeUiState.effectiveDraftId: String
    get() = draftId ?: mode.draftId

internal fun DraftPost.toComposeMode(): ComposeMode =
    when (mode) {
        DraftMode.Publish -> ComposeMode.NewPost
        DraftMode.Repost -> ComposeMode.Repost(targetStatusId.orEmpty(), repostTargetSummary.orEmpty())
        DraftMode.Comment -> ComposeMode.Comment(targetStatusId.orEmpty(), "")
        DraftMode.Reply -> ComposeMode.Reply(targetStatusId.orEmpty(), targetCommentId.orEmpty(), "")
    }

internal fun DraftPost.toComposeState(mode: ComposeMode): ComposeUiState =
    ComposeUiState(
        mode = mode,
        text = text,
        imageUris = imageUris,
        alsoRepost = alsoRepost,
        alsoComment = alsoComment,
        visibility = if (mode == ComposeMode.NewPost) visibility else PostVisibility.Public,
        draftId = id,
        videoUri = videoUri,
        declaration = declaration,
        videoDisplayName = videoDisplayName,
        contentWarning = contentWarning,
    )

internal fun ComposeUiState.toDraft(): DraftPost {
    val target =
        when (val mode = mode) {
            ComposeMode.NewPost -> Triple(DraftMode.Publish, null, null)
            is ComposeMode.Comment -> Triple(DraftMode.Comment, mode.statusId, null)
            is ComposeMode.Reply -> Triple(DraftMode.Reply, mode.statusId, mode.commentId)
            is ComposeMode.Repost -> Triple(DraftMode.Repost, mode.statusId, null)
        }
    return DraftPost(
        id = effectiveDraftId,
        mode = target.first,
        targetStatusId = target.second,
        targetCommentId = target.third,
        text = text,
        imageUris = imageUris,
        alsoRepost = alsoRepost,
        alsoComment = alsoComment,
        visibility = if (mode == ComposeMode.NewPost) visibility else PostVisibility.Public,
        videoUri = videoUri,
        declaration = declaration,
        videoDisplayName = videoDisplayName,
        repostTargetSummary = (mode as? ComposeMode.Repost)?.targetSummary?.takeIf(String::isNotBlank),
        contentWarning = contentWarning,
    )
}

internal val ComposeUiState.attachmentUris: List<String> get() = imageUris + listOfNotNull(videoUri)

internal val DraftPost.attachmentUris: List<String> get() = imageUris + listOfNotNull(videoUri)

internal fun Status.targetSummary(): String {
    val plain = RichText.plainText(text, textIsRaw)
    if (plain.codePointCount(0, plain.length) <= MAX_TARGET_SUMMARY) return plain
    return plain.substring(0, plain.offsetByCodePoints(0, MAX_TARGET_SUMMARY))
}
