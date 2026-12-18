package com.weiboreopen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_GONE
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED

class VideoUrlRecoveryTest {
    @Test
    fun signedForbiddenCanRefreshOnceButPlainDenialDoesNotConsumeAttempt() {
        val recovery = VideoUrlRecovery()
        assertFalse(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/livephoto.mp4?other=Expires"))
        assertFalse(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/movie.mp4?t=1"))
        assertFalse(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/movie.mp4?e=1"))
        assertFalse(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/movie.mp4?livephoto=1"))
        assertFalse(recovery.start(HTTP_UNAUTHORIZED, "https://video.weibo.com/movie.mp4?Expires=123"))
        assertTrue(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/movie.mp4?Expires=123"))
        assertFalse(recovery.start(HTTP_GONE))
    }

    @Test
    fun goneCanRefreshWithoutASignedUrl() {
        val recovery = VideoUrlRecovery()
        assertTrue(recovery.start(HTTP_GONE))
        assertFalse(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/movie.mp4?t=123"))
    }

    @Test
    fun wrapperSignedRedirectAllowsSameUrlOnceWhileDirectUrlRejectsSameUrl() {
        val wrapper = "https://video.weibo.com/media/play?livephoto=https%3A%2F%2Flivephoto.us.sinaimg.cn%2F0015.mov"
        val wrapperRecovery = VideoUrlRecovery()
        assertTrue(wrapperRecovery.start(HTTP_FORBIDDEN, signedUrl = true, allowSameUrl = true))
        assertEquals(wrapper, wrapperRecovery.replacement(listOf(wrapper), 0, wrapper))
        assertFalse(wrapperRecovery.start(HTTP_FORBIDDEN, signedUrl = true, allowSameUrl = true))

        val direct = "https://g.us.sinaimg.cn/clip.mp4?Expires=1"
        val refreshed = "https://g.us.sinaimg.cn/clip.mp4?Expires=2"
        val directRecovery = VideoUrlRecovery()
        assertTrue(directRecovery.start(HTTP_FORBIDDEN, signedUrl = true, allowSameUrl = false))
        assertNull(directRecovery.replacement(listOf(direct), 0, direct))
        assertEquals(refreshed, directRecovery.replacement(listOf(refreshed), 0, direct))
    }

    @Test
    fun redirectedForbiddenAndRejectedRedirectAreClassifiedAsDenied() {
        val signedRedirect = RuntimeException(RedirectedMediaForbidden(signed = true))
        assertTrue(signedRedirect.isMediaPlaybackDenied())
        assertFalse(signedRedirect.isMediaVerificationRequired())
        assertEquals(HTTP_FORBIDDEN, signedRedirect.mediaHttpStatus())
        assertTrue(signedRedirect.isSignedRedirectMediaFailure())
        assertTrue(signedRedirect.isSignedMediaFailure())

        val unsignedRedirect = RuntimeException(RedirectedMediaForbidden(signed = false))
        assertTrue(unsignedRedirect.isMediaPlaybackDenied())
        assertFalse(unsignedRedirect.isMediaVerificationRequired())
        assertEquals(HTTP_FORBIDDEN, unsignedRedirect.mediaHttpStatus())
        assertFalse(unsignedRedirect.isSignedRedirectMediaFailure())
        assertFalse(unsignedRedirect.isSignedMediaFailure())

        val plainReject = RuntimeException(MediaRedirectRejected(challenge = false))
        assertTrue(plainReject.isMediaPlaybackDenied())
        assertFalse(plainReject.isMediaVerificationRequired())

        val challengeReject = RuntimeException(MediaRedirectRejected(challenge = true))
        assertTrue(challengeReject.isMediaPlaybackDenied())
        assertTrue(challengeReject.isMediaVerificationRequired())
    }
}
