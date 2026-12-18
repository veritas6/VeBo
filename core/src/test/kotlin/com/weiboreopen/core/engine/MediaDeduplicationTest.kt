package com.weiboreopen.core.engine

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class MediaDeduplicationTest {
    @Test
    fun `name is stable across signed URLs and distinguishes different paths with same filename`() {
        val signedA = deterministicMediaStem("https://sample.sinaimg.cn/path/example.jpeg?token=1")
        val signedB = deterministicMediaStem("https://sample.sinaimg.cn/path/example.jpeg?token=2")
        val otherPath = deterministicMediaStem("https://sample.sinaimg.cn/other/example.jpeg?token=1")
        assertEquals(signedA, signedB)
        assertEquals("example_cb24e366", signedA)
        assertNotEquals(signedA, otherPath)
        val nameless = deterministicMediaStem("https://sample.sinaimg.cn/")
        assertEquals("VeBo_ce570ee74b085e31", nameless)
        assertEquals(nameless, deterministicMediaStem("https://sample.sinaimg.cn/"))
    }

    @Test
    fun `only the default album looks back and a named source never gets a legacy alias`() {
        assertEquals(listOf("VeBo", "WeiboReopen"), mediaLookupAlbums("VeBo"))
        assertEquals(listOf("收藏"), mediaLookupAlbums("收藏"))
        assertEquals(listOf("WeiboReopen"), mediaLookupAlbums("WeiboReopen"))
        val stem = deterministicMediaStem("https://sample.sinaimg.cn/path/VeBo.jpeg")
        assertEquals("VeBo_5b76b6bb", stem)
        assertFalse(mediaNames(stem, MediaKind.Image).any { it.startsWith("weibo_") })
    }

    @Test
    fun `existing completed media is returned without a network call or pending insert`() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = "http://127.0.0.1:${server.port}"
                val expectedStem = deterministicMediaStem("$origin/sample.png")
                val result =
                    MediaTransfer(loopbackOrigin = origin).saveWithDedup(
                        "/sample.png",
                        MediaKind.Image,
                        null,
                        { error("must not insert") },
                        { kind, names ->
                            assertEquals(MediaKind.Image, kind)
                            assertTrue("$expectedStem.png" in names)
                            "existing-uri" to "$expectedStem.png"
                        },
                    ) { error("must not download") }
                assertEquals(SavedMedia("existing-uri", "$expectedStem.png", true), result)
                assertEquals(0, server.requestCount)
            }
        }

    @Test
    fun `dedupe miss downloads using deterministic name and bytes save publishes PNG`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody("sample"))
                val origin = "http://127.0.0.1:${server.port}"
                val expectedStem = deterministicMediaStem("$origin/sample.v2.png")
                val transfer = MediaTransfer(loopbackOrigin = origin)
                val downloaded = TestPending()
                val result =
                    transfer.saveWithDedup(
                        "/sample.v2.png",
                        MediaKind.Image,
                        "override",
                        { file ->
                            assertEquals("$expectedStem.png", file.displayName)
                            downloaded
                        },
                        { _, _ -> null },
                    ) {}
                assertFalse(result.alreadyExisted)
                assertEquals("$expectedStem.png", result.displayName)
                assertEquals(1, server.requestCount)
                val pending = TestPending()
                val bytes = "sample PNG bytes".toByteArray()
                val saved =
                    transfer.saveImageBytes(bytes, "long-image.png", "image/png", { file ->
                        assertEquals(MediaFile(MediaKind.Image, "long-image.png", "image/png"), file)
                        pending
                    }) {}
                assertEquals("saved-uri" to "long-image.png", saved)
                assertArrayEquals(bytes, pending.bytes.toByteArray())
                assertTrue(pending.published)
                assertFalse(pending.discarded)
            }
        }

    @Test
    fun `nameless video matches the former hash name without downloading`() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = "http://127.0.0.1:${server.port}"
                val hash = deterministicMediaStem("$origin/").substringAfter('_')
                val legacy = "weibo_$hash.mp4"
                val result =
                    MediaTransfer(loopbackOrigin = origin).saveWithDedup(
                        "/",
                        MediaKind.Video,
                        null,
                        { error("must not insert") },
                        { _, names ->
                            assertTrue("VeBo_$hash.mp4" in names)
                            assertTrue(legacy in names)
                            "existing-uri" to legacy
                        },
                    ) { error("must not download") }
                assertEquals(SavedMedia("existing-uri", legacy, true), result)
                assertEquals(0, server.requestCount)
            }
        }

    @Test
    fun `invalid stem without dedup uses VeBo and timestamp`() =
        runBlocking {
            val saved =
                MediaTransfer().saveImageBytes(byteArrayOf(1), "??.png", "image/png", { TestPending() }) {}
            assertTrue(saved.second.matches(Regex("VeBo_[0-9]+[.]png")))
        }

    @Test
    fun `wrapped livephotos deduplicate by inner media identity without colliding`() =
        runBlocking {
            val bareA = "https://livephoto.us.sinaimg.cn/0015.mov"
            val wrapperPrefix = "https://video.weibo.com/media/play?livephoto="
            val wrappedA = "${wrapperPrefix}https%3A%2F%2Flivephoto.us.sinaimg.cn%2F0015.mov"
            val wrappedASigned =
                "${wrapperPrefix}https%3A%2F%2Flivephoto.us.sinaimg.cn%2F0015.mov%3FExpires%3D1"
            val wrappedB = "${wrapperPrefix}https%3A%2F%2Flivephoto.us.sinaimg.cn%2F0016.mov"
            val stemA = deterministicMediaStem(wrappedA)
            val stemB = deterministicMediaStem(wrappedB)
            assertEquals(deterministicMediaStem(bareA), stemA)
            assertEquals(stemA, deterministicMediaStem(wrappedASigned))
            assertNotEquals(stemA, stemB)

            val hit =
                MediaTransfer().saveWithDedup(
                    wrappedA,
                    MediaKind.Video,
                    null,
                    { error("must not insert") },
                    { kind, names ->
                        assertEquals(MediaKind.Video, kind)
                        assertTrue("$stemA.mov" in names)
                        "existing-live" to "$stemA.mov"
                    },
                ) { error("must not download") }
            assertEquals(SavedMedia("existing-live", "$stemA.mov", true), hit)
        }

    private class TestPending : PendingMedia<String> {
        val bytes = ByteArrayOutputStream()
        var published = false
        var discarded = false

        override fun open() = bytes

        override fun publish(): String {
            published = true
            return "saved-uri"
        }

        override fun discard() {
            discarded = true
        }
    }
}
