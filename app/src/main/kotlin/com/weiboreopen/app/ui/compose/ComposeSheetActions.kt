package com.weiboreopen.app.ui.compose

import androidx.compose.runtime.Immutable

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
