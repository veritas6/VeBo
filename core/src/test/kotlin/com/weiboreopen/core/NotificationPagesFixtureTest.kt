package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NotificationPagesFixtureTest {
    @Test
    fun eachCategoryHasTwoPagesAndOnlyItsOwnCursorIsRejectedOnce() =
        runBlocking {
            for (category in categories) {
                openServer().use { server ->
                    val repository = SocialRepository(client(server))
                    val ordinary = repository.notifications(category).value()
                    server.failOnce("notifications-${category.name.lowercase()}-2")
                    val pages = categories.associateWith { repository.notifications(it).value() }
                    val initial = pages.getValue(category)
                    val other = categories.first { it != category }
                    assertEquals(2, initial.items.size)
                    val ids =
                        pages.values
                            .flatMap { it.items }
                            .map(NotificationItem::id)
                    assertEquals(6, ids.distinct().size)
                    val cursor = requireNotNull(initial.nextCursor)
                    val otherCursor = requireNotNull(pages.getValue(other).nextCursor)
                    assertTrue(repository.notifications(category, otherCursor) is WeiboResult.Failure)
                    val otherPage = repository.notifications(other, otherCursor).value()
                    assertEquals(1, otherPage.items.size)
                    assertTrue(repository.notifications(category, cursor) is WeiboResult.Failure)
                    val last = repository.notifications(category, cursor).value()
                    assertEquals(3, (initial.items + last.items).map(NotificationItem::id).distinct().size)
                    assertEquals(null, last.nextCursor)
                    assertEquals(last, repository.notifications(category, cursor).value())
                    server.failOnce(null)
                    assertEquals(ordinary, repository.notifications(category).value())
                }
            }
        }

    @Test
    fun emptyUnknownIncompleteAndSourceSamplesAreExplicitAndIndependent() =
        runBlocking {
            openServer().use { server ->
                val api = client(server)
                val repository = SocialRepository(api)
                for (category in categories) {
                    server.failOnce("notifications-empty")
                    assertEquals(NotificationPage(emptyList(), null), repository.notifications(category).value())
                    server.failOnce("notifications-unknown")
                    assertTrue(repository.notifications(category) is WeiboResult.Failure)
                    server.failOnce("notifications-bad-row")
                    assertTrue(repository.notifications(category) is WeiboResult.Failure)
                }
                server.failOnce("notification-source")
                val notices = repository.notifications(MessageCategory.Comments).value().items
                assertEquals(listOf(RAW, RENDERED, RENDERED), notices.map(NotificationItem::text))
                assertEquals(listOf(RENDERED, RAW, RENDERED), notices.map(NotificationItem::targetText))
                for (notice in notices) {
                    val detail = api.show(requireNotNull(notice.targetStatusId)).payload()
                    val status = requireNotNull(WeiboPayloads(server.origin).status(detail))
                    assertEquals(notice.targetText, RichText.plainText(status.text, status.textIsRaw))
                }
                val revisions = repository.statusEditHistory("8901").value().revisions
                assertEquals(listOf(RENDERED, RAW), revisions.map(StatusEditRevision::text))
            }
        }

    @Test
    fun repeatedFirstPageRetainsFirstOccurrenceAndTarget() =
        runBlocking {
            openServer().use { server ->
                val repository = SocialRepository(client(server))
                server.failOnce("notifications-comments-2")
                val initial = repository.notifications(MessageCategory.Comments).value()
                assertEquals(listOf("9001", "9002"), initial.items.map(NotificationItem::id))
                server.failOnce("notifications-duplicate")
                val refreshed = repository.notifications(MessageCategory.Comments).value()
                assertEquals(initial.items, refreshed.items)
                val other = repository.notifications(MessageCategory.Likes).value()
                assertEquals(listOf("9201", "9202"), other.items.map(NotificationItem::id))
            }
        }

    @Test
    fun targetIdentityIsIndependentOfExcerptPresence() =
        runBlocking {
            openServer().use { server ->
                val repository = SocialRepository(client(server))
                server.failOnce("notifications-target-entry")
                val entries = repository.notifications(MessageCategory.Comments).value().items
                assertEquals(listOf("1005", "1004"), entries.map(NotificationItem::targetStatusId))
                assertTrue(entries.all { it.targetText.isNullOrBlank() })
                assertEquals(listOf("6005", "6004"), entries.map { it.actor.id })
                server.failOnce("notifications-target-control")
                val controls = repository.notifications(MessageCategory.Comments).value().items
                assertEquals("1005", controls.first().targetStatusId)
                assertEquals("独立原博摘要甲", controls.first().targetText)
                assertTrue(controls.drop(1).all { it.targetStatusId.isNullOrBlank() })
            }
        }

    @Test
    fun authorReturnSampleHasDistinctOrderedRowsAndActualAccountIdentity() =
        runBlocking {
            openServer().use { server ->
                val api = client(server)
                val own = api.currentUserId().value()
                assertEquals("6005", own)
                server.failOnce("notifications-author-return")
                val page = SocialRepository(api).notifications(MessageCategory.Comments).value()
                assertEquals((9001..9016).map(Int::toString), page.items.map(NotificationItem::id))
                assertEquals("回返定位样本1", page.items.first().text)
                val other = page.items.first().actor
                val self = page.items[1].actor
                assertEquals("6004", other.id)
                assertEquals(own, self.id)
                assertEquals("查询排除对照", page.items.last().text)
                assertEquals(null, page.nextCursor)
            }
        }

    private fun openServer(): LoopbackFixtureServer {
        val root = File("../fixtures/sanitized")
        return LoopbackFixtureServer { path -> root.resolve(path).readBytes() }
    }

    private fun client(server: LoopbackFixtureServer) = WeiboAjaxClient(server.origin, allowLoopback = true)

    private fun <T> WeiboResult<T>.value(): T = (this as WeiboResult.Success).value

    private fun ApiResult.payload() = (this as ApiResult.Success).payload

    private companion object {
        val categories = listOf(MessageCategory.Comments, MessageCategory.Mentions, MessageCategory.Likes)
        const val RAW = "A<br>B &amp; C"
        const val RENDERED = "A\nB & C"
    }
}
