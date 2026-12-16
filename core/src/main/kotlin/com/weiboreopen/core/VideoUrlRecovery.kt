package com.weiboreopen.core

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_GONE
import java.net.HttpURLConnection.HTTP_REQ_TOO_LONG

internal class VideoUrlRecovery {
    private var attempted = false

    fun start(
        statusCode: Int?,
        failedUrl: String? = null,
    ): Boolean = start(statusCode, failedUrl?.toHttpUrlOrNull()?.hasExpiringMediaSignature() == true)

    fun start(
        statusCode: Int?,
        signedUrl: Boolean,
    ): Boolean {
        val expired = statusCode == HTTP_GONE || statusCode == HTTP_FORBIDDEN && signedUrl
        if (attempted || !expired) return false
        attempted = true
        return true
    }

    fun replacement(
        urls: List<String>,
        index: Int,
        expiredUrl: String?,
    ): String? = urls.getOrNull(index)?.takeUnless { it.isBlank() || it == expiredUrl }
}

internal val signingParameters = setOf("expires", "ssig", "kid")

internal fun HttpUrl.hasExpiringMediaSignature(): Boolean =
    queryParameterNames.any { name ->
        name.lowercase() in signingParameters && queryParameterValues(name).any { !it.isNullOrBlank() }
    }

/** Returns true when the media server explicitly refused the request. */
fun Throwable.isMediaPlaybackDenied(): Boolean =
    when (mediaHttpStatus()) {
        HTTP_FORBIDDEN, HTTP_REQ_TOO_LONG -> true
        else -> causes().any { it is MediaRedirectRejected }
    }

@OptIn(UnstableApi::class)
internal object MediaLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long =
        if (loadErrorInfo.exception.isTerminalMediaResponse()) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)

    override fun isEligibleForFallback(exception: IOException): Boolean =
        !exception.isTerminalMediaResponse() && super.isEligibleForFallback(exception)
}

private fun Throwable.isTerminalMediaResponse(): Boolean = isMediaPlaybackDenied() || mediaHttpStatus() == HTTP_GONE

@OptIn(UnstableApi::class)
internal fun Throwable.mediaHttpStatus(): Int? =
    if (causes().any { it is RedirectedMediaForbidden }) HTTP_FORBIDDEN else httpResponseFailure()?.responseCode

@OptIn(UnstableApi::class)
internal fun Throwable.isSignedMediaFailure(): Boolean {
    val redirected = causes().filterIsInstance<RedirectedMediaForbidden>().firstOrNull()
    if (redirected != null) return redirected.signed
    val uri = httpResponseFailure()?.dataSpec?.uri
    val failedUrl = uri?.toString()?.toHttpUrlOrNull()
    return failedUrl?.hasExpiringMediaSignature() == true
}

@OptIn(UnstableApi::class)
private fun Throwable.httpResponseFailure(): HttpDataSource.InvalidResponseCodeException? =
    causes().filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()

private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this, Throwable::cause)
