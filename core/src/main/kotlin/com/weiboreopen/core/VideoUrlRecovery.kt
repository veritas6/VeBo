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
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED

private const val MAX_CAUSE_DEPTH = 16

data class PlaybackUrls(
    val video: String,
    val audio: String? = null,
)

internal class VideoUrlRecovery {
    private var attempted = false
    private var allowSameUrlRetry = false

    fun start(
        statusCode: Int?,
        failedUrl: String? = null,
    ): Boolean = start(statusCode, failedUrl?.toHttpUrlOrNull()?.hasExpiringMediaSignature() == true)

    fun start(
        statusCode: Int?,
        signedUrl: Boolean,
        allowSameUrl: Boolean = false,
    ): Boolean {
        val expired = statusCode == HTTP_GONE || statusCode == HTTP_FORBIDDEN && signedUrl
        if (attempted || !expired) return false
        attempted = true
        allowSameUrlRetry = allowSameUrl
        return true
    }

    fun accepts(
        fresh: PlaybackUrls,
        expired: PlaybackUrls?,
    ): Boolean =
        fresh.video.isNotBlank() &&
            fresh.audio?.isBlank() != true &&
            (expired?.audio == null) == (fresh.audio == null) &&
            (fresh != expired || allowSameUrlRetry && fresh.audio == null)

    fun replacement(
        urls: List<String>,
        index: Int,
        expiredUrl: String?,
    ): String? = urls.getOrNull(index)?.takeUnless { !accepts(PlaybackUrls(it), expiredUrl?.let(::PlaybackUrls)) }
}

internal val signingParameters = setOf("expires", "ssig", "kid")

internal fun HttpUrl.hasExpiringMediaSignature(): Boolean =
    queryParameterNames.any { name ->
        name.lowercase() in signingParameters && queryParameterValues(name).any { !it.isNullOrBlank() }
    }

/** Returns true when the media server explicitly refused the request. */
fun Throwable.isMediaPlaybackDenied(): Boolean =
    when (mediaHttpStatus()) {
        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN, HTTP_REQ_TOO_LONG -> true
        else -> causes().any { it is MediaRedirectRejected }
    }

/** Returns true when media loading hit an explicit auth or verification challenge rather than a plain CDN denial. */
fun Throwable.isMediaVerificationRequired(): Boolean =
    mediaHttpStatus() == HTTP_UNAUTHORIZED || causes().any { it is MediaRedirectRejected && it.challenge }

@OptIn(UnstableApi::class)
internal object MediaLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long =
        if (loadErrorInfo.exception.isTerminalMediaResponse()) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)

    override fun isEligibleForFallback(exception: IOException): Boolean =
        !exception.isTerminalMediaResponse() && super.isEligibleForFallback(exception)
}

private fun Throwable.isTerminalMediaResponse(): Boolean = isMediaPlaybackDenied() || mediaHttpStatus() == HTTP_GONE

@OptIn(UnstableApi::class)
fun Throwable.mediaHttpStatus(): Int? =
    if (causes().any { it is RedirectedMediaForbidden }) HTTP_FORBIDDEN else httpResponseFailure()?.responseCode

internal fun Throwable.isSignedRedirectMediaFailure(): Boolean =
    causes().filterIsInstance<RedirectedMediaForbidden>().firstOrNull()?.signed == true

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

private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this, Throwable::cause).take(MAX_CAUSE_DEPTH)
