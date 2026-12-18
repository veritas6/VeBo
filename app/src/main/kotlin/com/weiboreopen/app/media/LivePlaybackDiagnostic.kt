package com.weiboreopen.app.media

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import com.weiboreopen.core.mediaHttpStatus

private val HttpStatusCodes = 100..599
private val SourceIoCodes = 2000..2999
private val SourceFormatCodes = 3000..3999
private val DecoderCodes = 4000..4999

/** Only numeric or fixed-category evidence; exception details can contain media addresses. */
@OptIn(UnstableApi::class)
internal fun livePlaybackDiagnostic(error: PlaybackException): String {
    val status = error.mediaHttpStatus()?.takeIf { it in HttpStatusCodes }
    val category =
        when {
            status != null -> "http"
            error.errorCode in SourceIoCodes -> "source_io"
            error.errorCode in SourceFormatCodes -> "source_format"
            error.errorCode in DecoderCodes -> "decoder"
            else -> "other"
        }
    return "live_failure category=$category code=${error.errorCode} http=${status ?: 0}"
}
