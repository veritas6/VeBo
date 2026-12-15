package com.weiboreopen.app.media

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val EDGE_EXCLUSION_PX = 32f
private const val SEEK_RANGE_MS = 90_000L
private const val MIN_BRIGHTNESS = 0.05f
private const val MIN_PIP_WIDTH = 43
private const val MAX_PIP_WIDTH = 237
private const val PIP_HEIGHT = 100
private val DefaultPipAspectRatio = 16 to 9

enum class VideoGestureAxis { None, Seek, Brightness, Volume }

fun lockGestureAxis(
    dx: Float,
    dy: Float,
    startX: Float,
    widthPx: Float,
    slopPx: Float,
): VideoGestureAxis =
    when {
        startX <= EDGE_EXCLUSION_PX || startX >= widthPx - EDGE_EXCLUSION_PX -> VideoGestureAxis.None
        maxOf(abs(dx), abs(dy)) <= slopPx -> VideoGestureAxis.None
        abs(dx) >= abs(dy) -> VideoGestureAxis.Seek
        startX < widthPx / 2f -> VideoGestureAxis.Brightness
        else -> VideoGestureAxis.Volume
    }

fun computeSeekPreviewMs(
    startMs: Long,
    durationMs: Long,
    deltaX: Float,
    widthPx: Float,
): Long {
    val duration = durationMs.coerceAtLeast(0L)
    val delta = if (widthPx > 0f) deltaX / widthPx * minOf(SEEK_RANGE_MS, duration) else 0f
    return (startMs.toDouble() + delta).coerceIn(0.0, duration.toDouble()).roundToLong()
}

fun clampBrightness(
    startBrightness: Float,
    deltaY: Float,
    heightPx: Float,
): Float = (startBrightness - if (heightPx > 0f) deltaY / heightPx else 0f).coerceIn(MIN_BRIGHTNESS, 1f)

fun computeVolumeIndex(
    startVolume: Int,
    maxVolume: Int,
    deltaY: Float,
    heightPx: Float,
): Int {
    val maximum = maxVolume.coerceAtLeast(0)
    val delta = if (heightPx > 0f) deltaY / heightPx * maximum else 0f
    return (startVolume - delta).coerceIn(0f, maximum.toFloat()).roundToInt()
}

fun safePipAspectRatio(
    width: Int,
    height: Int,
): Pair<Int, Int> {
    if (width <= 0 || height <= 0) return DefaultPipAspectRatio
    val ratio = width.toDouble() / height
    return when {
        ratio < MIN_PIP_WIDTH.toDouble() / PIP_HEIGHT -> MIN_PIP_WIDTH to PIP_HEIGHT
        ratio > MAX_PIP_WIDTH.toDouble() / PIP_HEIGHT -> MAX_PIP_WIDTH to PIP_HEIGHT
        else -> width to height
    }
}
