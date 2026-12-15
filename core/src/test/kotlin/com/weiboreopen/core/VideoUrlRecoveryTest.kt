package com.weiboreopen.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_GONE

class VideoUrlRecoveryTest {
    @Test
    fun signedForbiddenCanRefreshOnceButPlainDenialDoesNotConsumeAttempt() {
        val recovery = VideoUrlRecovery()
        assertFalse(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/livephoto.mp4?other=Expires"))
        assertFalse(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/movie.mp4?t=1"))
        assertFalse(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/movie.mp4?e=1"))
        assertFalse(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/movie.mp4?livephoto=1"))
        assertTrue(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/movie.mp4?Expires=123"))
        assertFalse(recovery.start(HTTP_GONE))
    }

    @Test
    fun goneCanRefreshWithoutASignedUrl() {
        val recovery = VideoUrlRecovery()
        assertTrue(recovery.start(HTTP_GONE))
        assertFalse(recovery.start(HTTP_FORBIDDEN, "https://video.weibo.com/movie.mp4?t=123"))
    }
}
