package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class MixedImageSaveFixtureTest {
    @Test
    fun threeDistinctImagesWithOnePersistentGetFailure() =
        runBlocking {
            openFixtures().use { server ->
                server.failOnce("image-save-mixed")
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val post = WeiboPayloads(server.origin).feed(api.friends().payload()).posts.single()
                assertEquals("9801", post.id)
                val paths = listOf("/media/cover.jpg", "/media/portrait.jpg", "/media/quality-original.jpg")
                assertEquals(paths.map { server.origin + it }, post.media.map { (it as PostMedia.Picture).url })
                val client = OkHttpClient()

                fun assertAsset(path: String) {
                    client.newCall(Request.Builder().url(server.origin + path).build()).execute().use { response ->
                        assertEquals(200, response.code)
                        val expected = File("../fixtures/sanitized$path").readBytes()
                        assertArrayEquals(expected, requireNotNull(response.body).bytes())
                    }
                }

                paths.take(2).forEach(::assertAsset)
                repeat(2) {
                    val request = Request.Builder().url(server.origin + paths.last()).build()
                    client.newCall(request).execute().use { response ->
                        assertEquals(503, response.code)
                    }
                }
                server.failOnce(null)
                assertAsset(paths.last())
            }
        }
}
