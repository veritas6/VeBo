package com.weiboreopen.app.media

import android.content.pm.ActivityInfo
import androidx.compose.runtime.Immutable
import com.weiboreopen.core.PictureFocus

internal const val MINIMUM_ZOOM = 1f
internal const val MAXIMUM_ZOOM = 4f
private const val MINIMUM_SINGLE_ASPECT = 0.75f
private const val MAXIMUM_SINGLE_ASPECT = 2f
private const val LONG_PICTURE_MAX_ASPECT = 1f / 2.5f
private const val CENTER = 0.5f
private const val LARGE_GRID_COLUMNS = 3
private const val TWO_BY_TWO_COUNT = 4

internal data class GridLayout(
    val columns: Int,
    val rows: Int,
    val cellAspect: Float,
)

internal data class MediaSize(
    val width: Float,
    val height: Float,
)

internal data class MediaOffset(
    val x: Float,
    val y: Float,
)

internal fun mediaAspect(
    width: Number?,
    height: Number?,
): Float? {
    val w = width?.toFloat() ?: 0f
    val h = height?.toFloat() ?: 0f
    return (w / h).takeIf { w > 0 && h > 0 && it.isFinite() && it > 0 }
}

internal fun fullscreenVideoOrientation(
    fullscreen: Boolean,
    aspect: Float?,
): Int? =
    when {
        !fullscreen || aspect == null -> null
        aspect > 1f -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }

internal fun shouldCloseEndedVideo(
    enabled: Boolean,
    ended: Boolean,
    inPictureInPictureMode: Boolean,
): Boolean = enabled && ended && !inPictureInPictureMode

internal fun mediaGridLayout(
    count: Int,
    singleAspect: Float? = null,
): GridLayout {
    val columns =
        when (count) {
            0 -> return GridLayout(0, 0, 1f)
            1 -> 1
            2, TWO_BY_TWO_COUNT -> 2
            else -> LARGE_GRID_COLUMNS
        }
    val aspect = if (count == 1) (singleAspect ?: 1f).coerceIn(MINIMUM_SINGLE_ASPECT, MAXIMUM_SINGLE_ASPECT) else 1f
    return GridLayout(columns, (count + columns - 1) / columns, aspect)
}

internal fun isLongPicture(aspect: Float?) = aspect != null && aspect > 0f && aspect <= LONG_PICTURE_MAX_ASPECT

internal fun focusBias(
    focus: PictureFocus?,
    sourceAspect: Float,
    targetAspect: Float,
    alreadyCropped: Boolean = false,
): MediaOffset {
    if (focus == null || alreadyCropped) return MediaOffset(0f, 0f)
    return MediaOffset(
        x = axisBias(focus.x, focus.width, targetAspect / sourceAspect),
        y = axisBias(focus.y, focus.height, sourceAspect / targetAspect),
    )
}

private fun axisBias(
    start: Float?,
    extent: Float?,
    visibleFraction: Float,
): Float {
    if (start == null || !start.isFinite() || visibleFraction !in 0f..<1f) return 0f
    val end = (start + (extent?.takeIf { it.isFinite() && it > 0 } ?: 0f)).coerceIn(0f, 1f)
    val focusCenter = (start.coerceIn(0f, 1f) + end) * CENTER
    val maxOffset = (1f - visibleFraction) * CENTER
    return ((focusCenter - CENTER) / maxOffset).coerceIn(-1f, 1f)
}

private val resolutionToken = Regex("(?:^|_)([0-9]{3,4})p(?:_|$)")
private val hdLabels = setOf("hd", "mp4_hd_url", "stream_url_hd", "hevc_mp4_hd", "h265_mp4_hd", "高清")
private val sdLabels = setOf("sd", "ld", "mp4_sd_url", "stream_url", "hevc_mp4_ld", "h265_mp4_ld", "标清")

internal fun playbackLabel(
    quality: String?,
    height: Int? = null,
): String {
    val label = quality.orEmpty().trim().lowercase()
    val codec = if ("hevc" in label || "h265" in label) "HEVC" else ""
    val resolution = resolutionToken.find(label.replace(' ', '_'))?.groupValues?.get(1)
    val name =
        when {
            resolution != null -> "${resolution}P"
            label in hdLabels -> "高清"
            label in sdLabels -> "标清"
            height != null && height > 0 -> "${height}P"
            else -> ""
        }
    return listOf(name, codec).filter(String::isNotEmpty).joinToString(" ").ifEmpty { "默认" }
}

internal fun fitMediaSize(
    viewport: MediaSize,
    aspect: Float,
): MediaSize {
    val width = minOf(viewport.width, viewport.height * aspect)
    return MediaSize(width, width / aspect)
}

internal fun clampZoom(scale: Float): Float = scale.coerceIn(MINIMUM_ZOOM, MAXIMUM_ZOOM)

internal fun clampPan(
    offset: MediaOffset,
    zoom: Float,
    fitted: MediaSize,
    viewport: MediaSize,
): MediaOffset {
    val xLimit = ((fitted.width * zoom - viewport.width) * CENTER).coerceAtLeast(0f)
    val yLimit = ((fitted.height * zoom - viewport.height) * CENTER).coerceAtLeast(0f)
    return MediaOffset(
        x = if (xLimit > 0f) offset.x.coerceIn(-xLimit, xLimit) else 0f,
        y = if (yLimit > 0f) offset.y.coerceIn(-yLimit, yLimit) else 0f,
    )
}

/** Metadata for the selected image tier or video cover, indexed by the mixed list. */
@Immutable
data class MediaPreviewMetadata(
    val width: Int? = null,
    val height: Int? = null,
    val alreadyCropped: Boolean = false,
    val isGif: Boolean = false,
    val durationMs: Long? = null,
)
