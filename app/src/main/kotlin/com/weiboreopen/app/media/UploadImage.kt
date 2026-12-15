package com.weiboreopen.app.media

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt

private const val UPLOAD_LONG_EDGE = 2048
private const val UPLOAD_JPEG_QUALITY = 85

/** Decode with EXIF orientation applied and bound the decoded bitmap size before allocation. */
internal fun compressJpegForUpload(bytes: ByteArray): ByteArray? =
    try {
        val bitmap = decodeUploadBitmap(bytes)
        try {
            encodeUploadBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
    } catch (_: IOException) {
        null
    }

private fun encodeUploadBitmap(bitmap: Bitmap): ByteArray? =
    ByteArrayOutputStream().use { output ->
        if (bitmap.compress(Bitmap.CompressFormat.JPEG, UPLOAD_JPEG_QUALITY, output)) {
            output.toByteArray()
        } else {
            null
        }
    }

private fun decodeUploadBitmap(bytes: ByteArray): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val width = info.size.width
        val height = info.size.height
        val longest = maxOf(width, height)
        if (longest > UPLOAD_LONG_EDGE) {
            val scale = UPLOAD_LONG_EDGE.toFloat() / longest
            decoder.setTargetSize(
                (width * scale).roundToInt().coerceAtLeast(1),
                (height * scale).roundToInt().coerceAtLeast(1),
            )
        }
    }
