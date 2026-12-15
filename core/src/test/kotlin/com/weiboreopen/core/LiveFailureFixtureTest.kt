package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class LiveFailureFixtureTest {
    @Test
    fun single8kPictureResolvesAndServesOriginalCoverAndMotion() =
        runBlocking {
            openFixtures().use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val post = WeiboPayloads(server.origin).search(api.search("live8kfixture").payload()).posts.single()
                assertEquals("984", post.id)
                val picture = post.media.single() as PostMedia.Picture
                val paths = listOf("/media/live-cover-1.jpg", "/media/live-motion.mp4")
                assertEquals(server.origin + paths[0], picture.url)
                assertEquals(server.origin + paths[1], picture.livePhoto)
                val client = OkHttpClient()
                paths.zip(listOf(picture.url, requireNotNull(picture.livePhoto))).forEach { (path, url) ->
                    client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                        assertEquals(200, response.code)
                        assertArrayEquals(
                            File("../fixtures/sanitized$path").readBytes(),
                            requireNotNull(response.body).bytes(),
                        )
                    }
                }
            }
        }

    @Test
    fun firstStreamFailsOnceWithoutChangingEitherCoverOrOtherStream() {
        val root = File("../fixtures/sanitized")
        val diagnostics = mutableListOf<String>()
        LoopbackFixtureServer(onDiagnostic = { synchronized(diagnostics) { diagnostics.add(it) } }) { path ->
            root.resolve(path).readBytes()
        }.use { server ->
            val client = OkHttpClient()

            fun get(path: String): Pair<Int, ByteArray> =
                client.newCall(Request.Builder().url("${server.origin}/$path").build()).execute().use {
                    it.code to requireNotNull(it.body).bytes()
                }

            fun assertAsset(path: String) {
                val (status, bytes) = get(path)
                assertEquals(200, status)
                assertArrayEquals(root.resolve(path).readBytes(), bytes)
            }

            assertAsset("media/live-motion.mp4")
            server.failOnce(String("live-first".toCharArray()))
            assertAsset("media/live-cover-1.jpg")
            assertAsset("media/live-cover.jpg")
            assertAsset("media/live-motion-2.mp4")
            val (status, bytes) = get("media/live-motion.mp4")
            assertEquals(404, status)
            assertEquals(0, bytes.size)
            assertAsset("media/live-cover-1.jpg")
            assertEquals(listOf("live_first_stream=rejected"), synchronized(diagnostics) { diagnostics.toList() })
            assertAsset("media/live-motion.mp4")
            assertEquals(
                listOf("live_first_stream=rejected", "live_first_stream=accepted"),
                synchronized(diagnostics) { diagnostics.toList() },
            )
            server.failOnce(null)
            assertAsset("media/live-motion.mp4")
            assertAsset("media/live-cover-2.jpg")
        }
    }

    @Test
    fun deniedPlaybackFixturesKeepStaticCoverAndAlternateMotionAvailable() {
        openFixtures().use { server ->
            val client = OkHttpClient()

            fun status(path: String): Int =
                client.newCall(Request.Builder().url("${server.origin}/$path").build()).execute().use { it.code }

            for (denied in listOf(403, 414)) {
                server.failOnce("media-denied-$denied")
                repeat(2) {
                    assertEquals(denied, status("media/live-motion.mp4"))
                    assertEquals(denied, status("media/pip-motion.mp4"))
                }
                assertEquals(200, status("media/live-cover-1.jpg"))
                assertEquals(200, status("media/live-motion-2.mp4"))
            }
        }
    }

    @Test
    fun corruptLiveReturnsHttp200UntilManualReleaseAndRestoresOriginalBytes() {
        val root = File("../fixtures/sanitized")
        openFixtures().use { server ->
            val client = OkHttpClient()
            val url = "${server.origin}/media/live-motion.mp4"
            val original = root.resolve("media/live-motion.mp4").readBytes()
            server.failOnce("live-corrupt")
            repeat(2) {
                val request =
                    Request
                        .Builder()
                        .url(url)
                        .header("Range", "bytes=0-")
                        .build()
                client.newCall(request).execute().use { response ->
                    assertEquals(200, response.code)
                    assertArrayEquals(
                        "invalid synthetic media".encodeToByteArray(),
                        requireNotNull(response.body).bytes(),
                    )
                }
            }
            val release =
                Request
                    .Builder()
                    .url("${server.origin}/fixture/live/release")
                    .post("".toRequestBody())
                    .build()
            client.newCall(release).execute().use { assertEquals(200, it.code) }
            client.newCall(Request.Builder().url(url).build()).execute().use {
                assertEquals(200, it.code)
                assertArrayEquals(original, requireNotNull(it.body).bytes())
            }
        }
    }

    @Test
    fun heldStreamRejectsRepeatedReadsUntilExplicitRelease() {
        val root = File("../fixtures/sanitized")
        openFixtures().use { server ->
            val client = OkHttpClient()

            fun request(
                path: String,
                post: Boolean = false,
            ): Pair<Int, ByteArray> {
                val builder = Request.Builder().url("${server.origin}/$path")
                if (post) builder.post(ByteArray(0).toRequestBody())
                return client.newCall(builder.build()).execute().use { it.code to requireNotNull(it.body).bytes() }
            }

            assertEquals(404, request("fixture/live/release", true).first)
            server.failOnce("live-held")
            repeat(4) { assertEquals(404, request("media/live-motion.mp4").first) }
            assertEquals(200, request("media/live-cover-1.jpg").first)
            assertEquals(200, request("media/live-motion-2.mp4").first)
            assertEquals(404, request("fixture/live/release").first)
            assertEquals(404, request("media/live-motion.mp4").first)
            assertEquals(200, request("fixture/live/release", true).first)
            val (status, bytes) = request("media/live-motion.mp4")
            assertEquals(200, status)
            assertArrayEquals(root.resolve("media/live-motion.mp4").readBytes(), bytes)
            assertEquals(404, request("fixture/live/release", true).first)
        }
    }
}
