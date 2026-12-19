package com.weiboreopen.app.ui.compose

import androidx.compose.runtime.Immutable
import com.weiboreopen.core.ContentDeclaration
import com.weiboreopen.core.PostVisibility

const val MAX_POST_IMAGES = 9

@Immutable
data class PickedImagesResult(
    val uris: List<String>,
    val failedCount: Int = 0,
)

@Immutable
data class PickedVideoResult(
    val uri: String,
    val displayName: String?,
)

@Immutable
sealed interface ComposeMode {
    data object NewPost : ComposeMode

    @Immutable
    data class Repost(
        val statusId: String,
        val targetSummary: String,
    ) : ComposeMode

    @Immutable
    data class Comment(
        val statusId: String,
        val targetSummary: String,
    ) : ComposeMode

    @Immutable
    data class Reply(
        val statusId: String,
        val commentId: String,
        val replyToUser: String,
    ) : ComposeMode
}

@Suppress("TooManyFunctions") // Keep the existing immutable editor API and its new editing operations together.
@Immutable
data class ComposeUiState(
    val mode: ComposeMode = ComposeMode.NewPost,
    val text: String = "",
    val imageUris: List<String> = emptyList(),
    val alsoRepost: Boolean = false,
    val alsoComment: Boolean = false,
    val isSubmitting: Boolean = false,
    val error: String? = null,
    val visibility: PostVisibility? = PostVisibility.Public,
    val draftId: String? = null,
    val videoUri: String? = null,
    val declaration: ContentDeclaration = ContentDeclaration.Unselected,
    val videoDisplayName: String? = null,
    val contentWarning: Boolean = false,
    val initialCursorAtStart: Boolean = false,
) {
    val characterCount: Int get() = text.codePointCount(0, text.length)
    val imageLimit: Int
        get() =
            when (mode) {
                ComposeMode.NewPost -> MAX_POST_IMAGES
                is ComposeMode.Comment -> 1
                is ComposeMode.Repost, is ComposeMode.Reply -> 0
            }
    val canAddImages: Boolean get() = imageUris.size < imageLimit && !isSubmitting
    val canAddVideo: Boolean get() = mode == ComposeMode.NewPost && !isSubmitting
    val hasDeclaration: Boolean get() = declaration != ContentDeclaration.Unselected || contentWarning
    val unsupportedPublishReason: String?
        get() =
            when {
                mode == ComposeMode.NewPost && visibility == null -> "请重新选择阅读权限后再发布。"
                declaration == ContentDeclaration.Unrecognized -> "请重新选择内容声明后再发布。"
                videoUri != null && hasDeclaration -> "暂不支持发布视频及内容声明，请保留草稿。"
                videoUri != null -> "暂不支持发布视频，请保留草稿或移除视频。"
                hasDeclaration -> "暂不支持提交内容声明，请保留草稿或清除声明。"
                else -> null
            }
    val hasDraft: Boolean
        get() =
            text.isNotBlank() ||
                imageUris.isNotEmpty() ||
                videoUri != null ||
                hasDeclaration ||
                alsoRepost ||
                alsoComment ||
                (mode == ComposeMode.NewPost && visibility != PostVisibility.Public)

    val canSubmit: Boolean
        get() =
            !isSubmitting &&
                (text.isNotBlank() || imageUris.isNotEmpty()) &&
                validOptions &&
                unsupportedPublishReason == null

    private val validOptions: Boolean
        get() =
            imageUris.size <= imageLimit &&
                (!alsoRepost || mode is ComposeMode.Comment) &&
                (!alsoComment || mode is ComposeMode.Repost)

    fun editText(value: String): ComposeUiState = edit { copy(text = value, error = null) }

    fun addImages(uris: List<String>): ComposeUiState =
        if (canAddImages) {
            copy(
                imageUris = (imageUris + uris.filter(String::isNotBlank)).distinct().take(imageLimit),
                error = null,
            )
        } else {
            this
        }

    fun removeImage(uri: String): ComposeUiState = edit { copy(imageUris = imageUris - uri, error = null) }

    fun setVideo(
        uri: String?,
        displayName: String? = null,
    ): ComposeUiState =
        edit {
            if (mode == ComposeMode.NewPost) {
                copy(videoUri = uri, videoDisplayName = displayName.takeIf { uri != null }, error = null)
            } else {
                this
            }
        }

    fun setDeclaration(
        value: ContentDeclaration,
        warning: Boolean = contentWarning,
    ): ComposeUiState =
        edit {
            if (mode == ComposeMode.NewPost) {
                copy(declaration = value, contentWarning = warning, error = null)
            } else {
                this
            }
        }

    fun setAlsoRepost(selected: Boolean): ComposeUiState =
        edit { if (mode is ComposeMode.Comment) copy(alsoRepost = selected, error = null) else this }

    fun setAlsoComment(selected: Boolean): ComposeUiState =
        edit { if (mode is ComposeMode.Repost) copy(alsoComment = selected, error = null) else this }

    fun setVisibility(value: PostVisibility?): ComposeUiState =
        edit { if (mode == ComposeMode.NewPost) copy(visibility = value, error = null) else this }

    fun moveImage(
        fromIndex: Int,
        toIndex: Int,
    ): ComposeUiState =
        edit {
            if (fromIndex in imageUris.indices && toIndex in imageUris.indices && fromIndex != toIndex) {
                copy(
                    imageUris = imageUris.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }.toList(),
                    error = null,
                )
            } else {
                this
            }
        }

    fun insertMention(
        screenName: String,
        start: Int,
        end: Int,
    ): ComposeUiState = insertText("@${screenName.trim().removePrefix("@")} ", start, end)

    fun insertEmoji(
        shortcode: String,
        start: Int,
        end: Int,
    ): ComposeUiState =
        if (shortcode.length > 2 && shortcode.first() == '[' && shortcode.last() == ']') {
            insertText(shortcode, start, end)
        } else {
            this
        }

    fun insertText(
        value: String,
        start: Int,
        end: Int,
    ): ComposeUiState =
        edit {
            val range = insertionRange(start, end)
            copy(text = text.replaceRange(range.start, range.end, value), error = null)
        }

    fun beginSubmission(): ComposeUiState? = if (canSubmit) copy(isSubmitting = true, error = null) else null

    fun submissionFailed(message: String): ComposeUiState =
        if (isSubmitting) copy(isSubmitting = false, error = message) else this

    fun asDraft(): ComposeUiState = copy(isSubmitting = false, error = null)

    private inline fun edit(change: ComposeUiState.() -> ComposeUiState): ComposeUiState =
        if (isSubmitting) this else change()
}

internal data class EditorTextRange(
    val start: Int,
    val end: Int,
)

internal fun ComposeUiState.insertionRange(
    start: Int,
    end: Int,
): EditorTextRange {
    val lower = minOf(start, end).coerceIn(0, text.length)
    val upper = maxOf(start, end).coerceIn(0, text.length)
    val safeLower = if (text.splitsPair(lower)) lower - 1 else lower
    val safeUpper = if (text.splitsPair(upper)) upper + 1 else upper
    return EditorTextRange(safeLower, if (lower == upper) safeLower else safeUpper)
}

private fun String.splitsPair(index: Int): Boolean =
    index in 1..<length && this[index - 1].isHighSurrogate() && this[index].isLowSurrogate()

@Immutable
data class ComposeSheetActions(
    val onStateChange: (ComposeUiState) -> Unit,
    val onDismiss: () -> Unit,
    val onSubmit: () -> Unit,
    val onEmojiUsed: (String) -> Unit = {},
    val onOpenDraftBox: ((Boolean) -> Unit)? = null,
    val restoreDraftInput: Boolean = false,
    val onDraftInputRestored: () -> Unit = {},
)
