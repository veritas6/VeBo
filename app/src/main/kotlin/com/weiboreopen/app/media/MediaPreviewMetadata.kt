package com.weiboreopen.app.media

import androidx.compose.runtime.Immutable

/** Metadata for the selected image tier or video cover, indexed by the mixed list. */
@Immutable
data class MediaPreviewMetadata(
    val width: Int? = null,
    val height: Int? = null,
    val alreadyCropped: Boolean = false,
    val isGif: Boolean = false,
    val durationMs: Long? = null,
)
