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
        assertTrue(signedA.matches(Regex("example_[0-9a-f]{8}")))
        assertNotEquals(signedA, otherPath)
        val nameless = deterministicMediaStem("https://sample.sinaimg.cn/")
        assertTrue(nameless.matches(Regex("weibo_[0-9a-f]{16}")))
        assertEquals(nameless, deterministicMediaStem("https://sample.sinaimg.cn/"))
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
