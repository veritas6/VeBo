package com.weiboreopen.core

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class MediaRedirectTest {
    @Test
    fun followsAllowlistedCdnAndRelativeRedirectsWithoutCredentials() {
        val requests = mutableListOf<Request>()
        val client =
            redirectClient(requests) { request ->
                when (request.url.encodedPath) {
                    "/start" -> "https://video.weibocdn.com/next"
                    "/next" -> "../movie"
                    else -> null
                }
            }
        val request =
            request()
                .newBuilder()
                .header("Range", "bytes=64-")
                .header("Cookie", "synthetic")
                .header("Authorization", "synthetic")
                .header("X-XSRF-TOKEN", "synthetic")
                .build()

        client.newCall(request).execute().use { assertEquals(206, it.code) }
        assertEquals(listOf("/start", "/next", "/movie"), requests.map { it.url.encodedPath })
        for (hop in requests) {
            assertEquals("bytes=64-", hop.header("Range"))
            for (header in listOf("Cookie", "Authorization", "X-XSRF-TOKEN")) {
                assertEquals(null, hop.header(header))
            }
        }
    }

    @Test
    fun rejectsUnsafeTargetsBeforeSendingAnotherRequest() {
        val targets =
            listOf(
                "https://example.org/movie",
                "https://passport.weibo.com/movie",
                "/visitor/verify",
                "/%6cogin",
                "https://user@video.weibocdn.com/movie",
                "http" + "://video.weibocdn.com/movie",
            )
        for (target in targets) {
            val requests = mutableListOf<Request>()
            val client = redirectClient(requests) { target }
            assertThrows(IOException::class.java) { client.newCall(request()).execute().close() }
            assertEquals(listOf("/start"), requests.map { it.url.encodedPath })
        }
    }

    @Test
    fun capsRedirectLoopsAtThreeHops() {
        val requests = mutableListOf<Request>()
        val client = redirectClient(requests) { "/start" }
        assertThrows(IOException::class.java) { client.newCall(request()).execute().close() }
        assertEquals(4, requests.size)
    }

    private fun request() = Request.Builder().url("https://video.weibo.com/start").build()

    private fun redirectClient(
        requests: MutableList<Request>,
        location: (Request) -> String?,
    ): OkHttpClient =
        OkHttpClient
            .Builder()
            .followRedirects(false)
            .addInterceptor(SinaRefererInterceptor({ "test" }, null, followMediaRedirects = true))
            .addInterceptor { chain ->
                val request = chain.request()
                requests += request
                val target = location(request)
                Response
                    .Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(if (target == null) 206 else 302)
                    .message("test")
                    .body("".toResponseBody())
                    .apply { if (target != null) header("Location", target) }
                    .build()
            }.build()
}
