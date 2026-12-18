package com.weiboreopen.app.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.weiboreopen.core.isMediaPlaybackDenied
import com.weiboreopen.core.isMediaVerificationRequired
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
@OptIn(UnstableApi::class)
class LivePlaybackDiagnosticTest {
    @Test
    fun reportsOnlyCodeAndHttpStatusWithoutExceptionText() {
        val cause =
            HttpDataSource.InvalidResponseCodeException(
                403,
                "synthetic response message",
                null,
                emptyMap(),
                DataSpec(Uri.parse("https://example.invalid/private-media")),
                byteArrayOf(),
            )
        val error = PlaybackException("synthetic address", cause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        assertEquals("live_failure category=http code=2004 http=403", livePlaybackDiagnostic(error))
        assertTrue(error.isMediaPlaybackDenied())
        assertFalse(error.isMediaVerificationRequired())
        val unauthorizedCause =
            HttpDataSource.InvalidResponseCodeException(
                401,
                null,
                null,
                emptyMap(),
                DataSpec(Uri.parse("https://example.invalid/private-media")),
                byteArrayOf(),
            )
        val unauthorized =
            PlaybackException(null, unauthorizedCause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        assertEquals("live_failure category=http code=2004 http=401", livePlaybackDiagnostic(unauthorized))
        assertTrue(unauthorized.isMediaPlaybackDenied())
        assertTrue(unauthorized.isMediaVerificationRequired())
    }

    @Test
    fun distinguishesSourceFormatAndDecoderWithoutInventingHttpStatus() {
        val format = PlaybackException(null, null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
        val decoder = PlaybackException(null, null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        assertEquals(
            "live_failure category=source_format code=${format.errorCode} http=0",
            livePlaybackDiagnostic(format),
        )
        assertEquals("live_failure category=decoder code=${decoder.errorCode} http=0", livePlaybackDiagnostic(decoder))
    }
}
