package com.weiboreopen.app.media

import android.util.LruCache
import androidx.compose.runtime.staticCompositionLocalOf

/** Decoded preview geometry, independent of the tile's composition and Coil's bitmap lifetime. */
internal class MediaGeometryCache {
    var sourceGrid: ThumbnailGrid? = null
    private val aspects = LruCache<String, Float>(MAX_ENTRIES)

    fun aspect(source: String?): Float? = source?.let(aspects::get)

    fun record(
        source: String?,
        aspect: Float,
    ) {
        if (source != null && aspect.isFinite() && aspect > 0f) aspects.put(source, aspect)
    }

    private companion object {
        const val MAX_ENTRIES = 2048
    }
}

internal val LocalMediaGeometryCache = staticCompositionLocalOf<MediaGeometryCache?> { null }
