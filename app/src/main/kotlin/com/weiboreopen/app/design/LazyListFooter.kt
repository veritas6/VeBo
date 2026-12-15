package com.weiboreopen.app.design

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable

/**
 * Appends a trailing footer item whose key switches between the empty and populated states so
 * [androidx.compose.foundation.lazy.LazyListState] never anchors the initial loading/empty footer
 * at index 0 and jumps to the bottom once the first async page arrives.
 */
fun LazyListScope.trailingFooterItem(
    baseKey: String,
    empty: Boolean,
    contentType: String = "feedback",
    content: @Composable LazyItemScope.() -> Unit,
) {
    item(
        key = if (empty) "$baseKey-initial" else baseKey,
        contentType = contentType,
        content = content,
    )
}
