package com.weiboreopen.app

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Surface
import java.util.zip.CRC32

private const val SAMPLE_WIDTH = 480
private const val SAMPLE_HEIGHT = 270
private const val BLACK_LIMIT = 12
private const val BAR_TOLERANCE = 70
private const val BAR_SAMPLE_DIVISIONS = 10
private const val BAR_MIN_MATCHES = 5
private const val STAMP_HEIGHT_DIVISOR = 8
private const val STAMP_WIDTH_DIVISOR = 3
private const val STAMP_SAMPLE_STEP = 2
private const val STAMP_CHANNEL_QUANTIZATION = 32

/** Never copy frames from real-account or arbitrary fixture media. */
internal fun isPipMotionFixture(uri: Uri?): Boolean = uri?.toString() == "http://127.0.0.1:18765/media/pip-motion.mp4"

internal data class PipFramePattern(
    val peak: Int,
    val matchingBars: Int,
    val stamp: Long,
) {
    val classification: String
        get() =
            when {
                peak <= BLACK_LIMIT -> "sampled_black"
                matchingBars == 6 -> "motion_fixture"
                else -> "unknown"
            }
}

/** Sample only the known test pattern, never persist a bitmap or claim the fingerprint is a decoded frame number. */
internal fun inspectPipFrame(
    bitmap: Bitmap,
    pixels: IntArray,
): PipFramePattern {
    val width = bitmap.width
    val height = bitmap.height
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    val expected = intArrayOf(Color.RED, Color.GREEN, Color.YELLOW, Color.BLUE, Color.MAGENTA, Color.CYAN)
    val peak = pixels.maxOf { maxOf(Color.red(it), Color.green(it), Color.blue(it)) }
    var matchingBars = 0
    for (band in expected.indices) {
        var matches = 0
        val barCenter = width * (band * 2 + 1) / (expected.size * 2)
        for (row in 1 until BAR_SAMPLE_DIVISIONS) {
            val pixel = pixels[(height * row / BAR_SAMPLE_DIVISIONS) * width + barCenter]
            if (pixel.matchesBar(expected[band])) matches++
        }
        if (matches >= BAR_MIN_MATCHES) matchingBars++
    }
    val stamp = CRC32()
    // The upper-left source region contains the synthetic timecode and frame stamp.
    for (y in 0 until bitmap.height / STAMP_HEIGHT_DIVISOR step STAMP_SAMPLE_STEP) {
        for (x in 0 until bitmap.width / STAMP_WIDTH_DIVISOR step STAMP_SAMPLE_STEP) {
            val pixel = pixels[y * width + x]
            stamp.update(Color.red(pixel) / STAMP_CHANNEL_QUANTIZATION)
            stamp.update(Color.green(pixel) / STAMP_CHANNEL_QUANTIZATION)
            stamp.update(Color.blue(pixel) / STAMP_CHANNEL_QUANTIZATION)
        }
    }
    return PipFramePattern(peak, matchingBars, stamp.value)
}

private fun Int.matchesBar(expected: Int): Boolean =
    kotlin.math.abs(Color.red(this) - Color.red(expected)) <= BAR_TOLERANCE &&
        kotlin.math.abs(Color.green(this) - Color.green(expected)) <= BAR_TOLERANCE &&
        kotlin.math.abs(Color.blue(this) - Color.blue(expected)) <= BAR_TOLERANCE

/** Application-thread observation, at most one specific Surface copy in flight. */
internal class PipSurfaceProbe(
    private val report: (String, String) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var bitmap: Bitmap? = null
    private val pixels = IntArray(SAMPLE_WIDTH * SAMPLE_HEIGHT)
    private var copying = false
    private var closed = false
    private var sequence = 0L

    fun request(
        surface: Surface,
        sessionFields: String,
        stillCurrent: () -> Boolean,
    ) {
        if (closed || copying || !surface.isValid) return
        val target =
            bitmap ?: Bitmap.createBitmap(SAMPLE_WIDTH, SAMPLE_HEIGHT, Bitmap.Config.ARGB_8888).also { bitmap = it }
        val id = ++sequence
        val start = SystemClock.elapsedRealtime()
        val fields = "copy=$id request_ms=$start surface=${System.identityHashCode(surface)} $sessionFields"
        copying = true
        report("surface_copy_request", fields)
        try {
            PixelCopy.request(
                surface,
                target,
                { result ->
                    copying = false
                    val finished = SystemClock.elapsedRealtime()
                    val current = !closed && stillCurrent()
                    val pattern = if (result == PixelCopy.SUCCESS && current) inspectPipFrame(target, pixels) else null
                    val measured =
                        pattern
                            ?.let {
                                "pattern=${it.classification} peak=${it.peak} bars=${it.matchingBars} stamp=${it.stamp}"
                            }.orEmpty()
                    report(
                        "surface_copy_result",
                        "$fields callback_ms=$finished result=$result current=$current $measured",
                    )
                    if (closed) recycle()
                },
                handler,
            )
        } catch (_: IllegalArgumentException) {
            copying = false
            report("surface_copy_rejected", "$fields callback_ms=${SystemClock.elapsedRealtime()}")
        }
    }

    fun close() {
        closed = true
        if (!copying) recycle()
    }

    private fun recycle() {
        bitmap?.recycle()
        bitmap = null
    }
}
