package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingFixtureTest {
    @Test
    fun `isolated reading sample preserves both anchors and mixed media geometry inputs`() =
        runBlocking {
            openFixtures().use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val payloads = WeiboPayloads(server.origin)
                server.configureReadingBc(true)
                val posts = payloads.feed(api.friends().payload()).posts
                assertEquals((8110 downTo 8100).map(Int::toString), posts.map { it.id })
                assertEquals(setOf(0, 1, 9), posts.map { it.media.size }.toSet())
                assertEquals(1, posts.single { it.id == "8108" }.media.size)
                assertEquals(9, posts.single { it.id == "8104" }.media.size)
                assertEquals(posts, payloads.feed(api.friends().payload()).posts)
                server.configureReadingBc(true, calibratedB = true)
                val calibrated = payloads.feed(api.friends().payload()).posts
                assertEquals(posts.filterNot { it.id == "8108" }, calibrated.filterNot { it.id == "8108" })
                val originalB = posts.single { it.id == "8108" }
                val calibratedB = calibrated.single { it.id == "8108" }
                assertEquals(originalB.media, calibratedB.media)
                val expectedText =
                    originalB.text
                        .lines()
                        .take(2)
                        .joinToString("\n")
                assertEquals(expectedText, calibratedB.text)
                server.configureReadingBc(true)
                assertEquals(posts, payloads.feed(api.friends().payload()).posts)
                server.configureReadingBc(false, calibratedB = true)
                assertTrue(payloads.feed(api.friends().payload()).posts.any { it.id == "1005" })
            }
        }

    @Test
    fun `time order sample has distinct parsed dates and preserves default fixtures`() =
        runBlocking {
            openFixtures().use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val payloads = WeiboPayloads(server.origin)
                server.configureReadingBc(false, timeOrder = true)
                val initial = payloads.feed(api.friends().payload())
                val posts = initial.posts
                assertEquals("8701", initial.nextCursor)
                assertEquals((8721 downTo 8701).map(Int::toString), posts.map { it.id })
                val dates = posts.map { requireNotNull(it.createdAt) }
                assertTrue(dates.zipWithNext().all { (newer, older) -> newer > older })
                assertEquals(listOf("8712", "8711", "8710"), posts.subList(9, 12).map { it.id })
                val older = payloads.feed(api.friends(maxId = initial.nextCursor).payload())
                assertEquals(listOf("8699", "8698"), older.posts.map { it.id })
                assertEquals(null, older.nextCursor)
                assertTrue(requireNotNull(older.posts.first().createdAt) < dates.last())
                val refreshed = payloads.feed(api.friends().payload())
                assertEquals(listOf("8723", "8722", "8721", "8720"), refreshed.posts.map { it.id })
                assertTrue(requireNotNull(refreshed.posts[1].createdAt) > dates.first())
                assertEquals(posts.take(2), refreshed.posts.drop(2))
                assertEquals(refreshed, payloads.feed(api.friends().payload()))
                server.configureReadingBc(false, timeOrder = true)
                assertEquals(initial, payloads.feed(api.friends().payload()))
                server.configureReadingBc(false)
                assertTrue(payloads.feed(api.friends().payload()).posts.any { it.id == "1005" })
            }
        }
}
