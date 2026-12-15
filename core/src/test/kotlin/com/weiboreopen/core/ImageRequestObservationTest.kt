package com.weiboreopen.core

import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.ReverseTimelineEngine
import com.weiboreopen.core.engine.TimelineEntry
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

class ImageRequestObservationTest {
    @Test
    fun recordsOnlyScopedSyntheticGetStartsAndReceipts() =
        runBlocking {
            val events = CopyOnWriteArrayList<String>()
            val clock = AtomicLong()
            val root = File("../fixtures/sanitized")
            val fixture = LoopbackFixtureServer(onDiagnostic = { events.add(it) }) { root.resolve(it).readBytes() }
            fixture.use { server ->
                val listener = server.configureImageObservation(TRIAL, clock::incrementAndGet)
                val client = OkHttpClient.Builder().eventListener(listener).build()
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val page = WeiboPayloads(server.origin).feed(api.friends().payload())
                val target = findScrollTarget(page)
                val picture = target.media.single() as PostMedia.Picture
                val targets =
                    listOf(
                        "avatar" to requireNotNull(target.author.avatar),
                        "body-preview" to picture.preferredUrl(small = true),
                        "body-original" to picture.preferredUrl(small = false),
                    )
                for ((_, url) in targets) {
                    assertAsset(client, root, url)
                }
                assertAsset(client, root, "${server.origin}/media/avatar.jpg?image_trial=outside")
                assertAsset(client, root, "${server.origin}/media/cover.jpg?image_trial=$TRIAL")
                val expected =
                    targets.flatMapIndexed { index, (asset, _) ->
                        val seq = 2 * index + 1
                        listOf(
                            "image_trial phase=client_start asset=$asset seq=$seq ns=$seq",
                            "image_trial phase=server_receive asset=$asset seq=${seq + 1} ns=${seq + 1}",
                        )
                    }
                assertEquals(expected, events)
                assertFalse(events.any { TRIAL in it || server.origin in it })
            }
        }

    private fun findScrollTarget(page: FeedPage): Status {
        val engine = ReverseTimelineEngine("image-trial")
        val entries = engine.buildDisplayList(page.visiblePosts, emptyList(), FeedSortOrder.NewestFirst)
        val displayed = entries.filterIsInstance<TimelineEntry.Post>().map { it.status }
        val targetIndex = displayed.indexOfFirst { it.id == "988" }
        assertEquals("posts before the target in the default feed", 8, targetIndex)
        assertEquals("posts after the target in the default feed", 12, displayed.lastIndex - targetIndex)
        assertEquals(displayed.size, displayed.map { it.id }.distinct().size)
        assertEquals("时序样本21，09:21，独立短帖。", displayed.first().text)
        return displayed[targetIndex]
    }

    private fun assertAsset(
        client: OkHttpClient,
        root: File,
        url: String,
    ) {
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
            val expected = root.resolve(request.url.encodedPath.removePrefix("/")).readBytes()
            assertArrayEquals(expected, requireNotNull(response.body).bytes())
        }
    }

    private companion object {
        const val TRIAL = "421da80b985445c9ad9d49236158ef11"
    }
}
