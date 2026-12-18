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
                "https://example.org/movie" to false,
                "https://example.org/login" to false,
                "https://passport.weibo.com/movie" to true,
                "/visitor/verify" to true,
                "/%6cogin" to true,
                "https://user@video.weibocdn.com/movie" to false,
                ("http" + "://video.weibocdn.com/movie") to false,
            )
        for ((target, expectedChallenge) in targets) {
            val requests = mutableListOf<Request>()
            val client = redirectClient(requests) { target }
            val rejected =
                assertThrows(MediaRedirectRejected::class.java) { client.newCall(request()).execute().close() }
            assertEquals("target=$target", expectedChallenge, rejected.challenge)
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

    @Test
    fun followsLivePhotoWrapperRedirectToSignedCdnPreservingRangeAndReferer() {
        val requests = mutableListOf<Request>()
        val wrapper = "https://video.weibo.com/media/play?livephoto=https%3A%2F%2Flivephoto.us.sinaimg.cn%2F0015.mov"
        val signed = "https://livephoto.us.sinaimg.cn/0015.mov?Expires=1797588580&ssig=abc&KID=unistore,video"
        val client =
            redirectClient(requests) { request ->
                if (request.url.encodedPath == "/media/play") signed else null
            }
        val req =
            Request
                .Builder()
                .url(wrapper)
                .header("Range", "bytes=0-31")
                .header("Cookie", "synthetic")
                .build()
        client.newCall(req).execute().use { response ->
            assertEquals(206, response.code)
            assertEquals(signed, response.request.url.toString())
        }
        assertEquals(listOf(wrapper, signed), requests.map { it.url.toString() })
        for (hop in requests) {
            assertEquals("bytes=0-31", hop.header("Range"))
            assertEquals(WEIBO_HOME, hop.header("Referer"))
            assertEquals(null, hop.header("Cookie"))
        }
    }

    @Test
    fun rejectsUnsafeLivePhotoWrapperBeforeSendingNetworkRequest() {
        val requests = mutableListOf<Request>()
        val client = redirectClient(requests) { null }
        val invalid = "https://video.weibo.com/media/play?livephoto=https%3A%2F%2Fexample.invalid%2Fclip.mov"
        assertThrows(MediaRedirectRejected::class.java) {
            client.newCall(Request.Builder().url(invalid).build()).execute().close()
        }
        assertEquals(emptyList<Request>(), requests)
    }

    @Test
    fun resolvesCommentPicturePageToLargeSinaimgAndCachesIt() {
        val requests = mutableListOf<Request>()
        val compic = "https://photo.weibo.com/h5/comment/compic_id/1022:2305970123456789abcdef0123456789"
        val pid = "abcdef123y0000000000000000000000"
        val html = """<html><body><img src="https://wx2.sinaimg.cn/bmiddle/$pid.jpg"></body></html>"""
        val client =
            OkHttpClient
                .Builder()
                .followRedirects(false)
                .addInterceptor(SinaRefererInterceptor({ "test" }, null))
                .addInterceptor { chain ->
                    val req = chain.request()
                    requests += req
                    if (req.url.host == "photo.weibo.com") {
                        Response
                            .Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", "text/html;charset=utf-8")
                            .body(html.toResponseBody())
                            .build()
                    } else {
                        Response
                            .Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", "image/jpeg")
                            .body("jpeg-bytes".toResponseBody())
                            .build()
                    }
                }.build()

        client.newCall(Request.Builder().url(compic).build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("image/jpeg", resp.header("Content-Type"))
            assertEquals("https://wx2.sinaimg.cn/large/$pid.jpg", resp.request.url.toString())
            assertEquals("jpeg-bytes", resp.body?.string())
        }
        client.newCall(Request.Builder().url(compic).build()).execute().use { resp ->
            assertEquals("https://wx2.sinaimg.cn/large/$pid.jpg", resp.request.url.toString())
        }
        assertEquals(
            listOf(compic, "https://wx2.sinaimg.cn/large/$pid.jpg", "https://wx2.sinaimg.cn/large/$pid.jpg"),
            requests.map { it.url.toString() },
        )
    }

    @Test
    fun rejectsUnsafeImageTargetsInsideCommentPicturePage() {
        val compic = "https://photo.weibo.com/h5/comment/compic_id/1022:230597bad"
        val html = """<html><body><img src="https://example.org/evil.jpg"></body></html>"""
        val client =
            OkHttpClient
                .Builder()
                .followRedirects(false)
                .addInterceptor(SinaRefererInterceptor({ "test" }, null))
                .addInterceptor { chain ->
                    val req = chain.request()
                    Response
                        .Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "text/html")
                        .body(html.toResponseBody())
                        .build()
                }.build()
        assertThrows(IOException::class.java) {
            client.newCall(Request.Builder().url(compic).build()).execute().close()
        }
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
