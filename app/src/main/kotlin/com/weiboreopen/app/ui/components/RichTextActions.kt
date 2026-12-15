package com.weiboreopen.app.ui.components

import androidx.compose.runtime.Immutable

@Immutable
data class RichTextActions(
    val onTopicClick: (String) -> Unit,
    val onUserClick: (String) -> Unit,
    val onUrlClick: (String) -> Unit,
)
