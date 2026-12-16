package com.weiboreopen.app.media

import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.roundToInt

private const val MAX_ASPECT_ERROR = 0.02f
private const val STRIP_EDGE_LIMIT = 3072

private data class ReadingStrip(
    val image: ImageBitmap,
    val top: Int,
    val bottom: Int,
    val height: Int,
)

internal fun readingStripBounds(
    height: Int,
    visible: Int,
    center: Int,
): IntRange {
    val step = (visible / 2).coerceAtLeast(1)
    val first = (center / step * step - visible).coerceAtLeast(0)
    return first until minOf(height, first + visible * 2)
}

@Composable
internal fun TallPicture(
    cacheKey: String,
    zoom: ImageZoom,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var strip by remember(cacheKey) { mutableStateOf<ReadingStrip?>(null) }
    LaunchedEffect(cacheKey, zoom.viewport) {
        val cache = SingletonImageLoader.get(context).diskCache ?: return@LaunchedEffect
        readStrips(cache, cacheKey, zoom) { strip = it }
    }
    val current = strip ?: return
    Canvas(modifier.fillMaxSize()) {
        val width = size.height * zoom.aspect
        val unit = size.height / current.height
        withTransform({
            translate((size.width - width) / 2, current.top * unit)
            val stripHeight = (current.bottom - current.top) * unit
            scale(width / current.image.width, stripHeight / current.image.height, Offset.Zero)
        }) { drawImage(current.image) }
    }
}

private suspend fun readStrips(
    cache: DiskCache,
    key: String,
    zoom: ImageZoom,
    show: (ReadingStrip) -> Unit,
) {
    try {
        withContext(Dispatchers.IO) {
            cache.openSnapshot(key)?.use { file ->
                val decoder = BitmapRegionDecoder.newInstance(file.data.toString()) ?: return@use
                try {
                    decodeVisible(decoder, zoom, show)
                } finally {
                    decoder.recycle()
                }
            }
        }
    } catch (_: IOException) {
        // The fitted Coil image remains visible when the disk entry is unavailable.
    }
}

private suspend fun decodeVisible(
    decoder: BitmapRegionDecoder,
    zoom: ImageZoom,
    show: (ReadingStrip) -> Unit,
) {
    val height = decoder.height
    val width = decoder.width
    val ratio = width.toFloat() / height
    if (kotlin.math.abs(ratio / zoom.aspect - 1f) > MAX_ASPECT_ERROR) return
    withContext(Dispatchers.Main.immediate) { zoom.aspect = ratio }
    val factor = width / zoom.viewport.width
    val visible = (zoom.viewport.height * factor).roundToInt().coerceIn(1, height)
    val options = BitmapFactory.Options().apply { inSampleSize = 1 }
    while (width / options.inSampleSize > STRIP_EDGE_LIMIT || visible / options.inSampleSize > STRIP_EDGE_LIMIT) {
        options.inSampleSize *= 2
    }
    snapshotFlow {
        val center = height / 2 - (zoom.boundedOffset.y * factor / zoom.scale).roundToInt()
        readingStripBounds(height, visible, center)
    }.collect { range ->
        val bounds = Rect(0, range.first, width, range.last + 1)
        val bitmap = decoder.decodeRegion(bounds, options) ?: return@collect
        show(ReadingStrip(bitmap.asImageBitmap(), bounds.top, bounds.bottom, height))
    }
}
