package com.weiboreopen.app

import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class LocalMessageReadStateTest {
    private val application = RuntimeEnvironment.getApplication()
    private val room = WeiboDatabase.open(application, "message-read-test.db")

    @After
    fun closeRoom() {
        room.close()
        application.deleteDatabase("message-read-test.db")
    }

    @Test
    fun oneTapReadPersistsLocallyAndNewMessagesReappear() {
        val state = LocalMessageReadState(application, "read-test")
        val peer = com.weiboreopen.core.Author("synthetic-peer", "test", null)
        val thread = com.weiboreopen.core.DirectMessageThread(peer, "fixture", java.time.Instant.EPOCH, 2)
        val initial = com.weiboreopen.core.UnreadSummary(comments = 3, mentions = 1, directMessages = 2)
        assertEquals(initial, state.observe(initial))
        assertEquals(2, state.observe(listOf(thread)).single().unreadCount)
        assertEquals(0, state.acknowledge().total)
        assertEquals(0, state.visibleThreads(listOf(thread)).single().unreadCount)
        val reopened = LocalMessageReadState(application, "read-test")
        assertEquals(0, reopened.observe(initial).total)
        assertEquals(0, reopened.observe(listOf(thread)).single().unreadCount)
        assertEquals(1, reopened.observe(initial.copy(comments = 4)).comments)
        assertEquals(
            1,
            reopened
                .observe(
                    listOf(thread.copy(updatedAt = java.time.Instant.ofEpochSecond(1), unreadCount = 1)),
                ).single()
                .unreadCount,
        )
        assertEquals(initial, LocalMessageReadState(application, "other-test").observe(initial))
    }

    @Test
    fun updatedConversationReappearsInSummaryWithUnchangedServerTotal() {
        val peer = com.weiboreopen.core.Author("peer-a", "A", null)
        val a = com.weiboreopen.core.DirectMessageThread(peer, "A1", java.time.Instant.EPOCH, 1)
        val summary = com.weiboreopen.core.UnreadSummary(directMessages = 1)
        val state = LocalMessageReadState(application, "replacement-read")
        state.observe(summary)
        state.observe(listOf(a))
        state.acknowledge()
        val replacement = a.copy(lastText = "A2", updatedAt = java.time.Instant.ofEpochSecond(1))
        assertEquals(1, state.observe(listOf(replacement)).single().unreadCount)
        assertEquals(1, state.observe(summary).directMessages)
        assertEquals(1, state.observe(summary).directMessages)
    }

    @Test
    fun sameSecondSameTextReplacementRequiresItsOwnMessageId() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.url("/").toString().trimEnd('/')
                val repository =
                    WeiboRepository(WeiboAjaxClient(origin, allowLoopback = true), room, WeiboPayloads(origin))
                val state = LocalMessageReadState(application, "same-second-read")
                val date = "Mon Nov 23 09:20:00 +0800 2026"

                fun entry(id: String) = """{"id":"$id","sender_id":"a","text":"same","created_at":"$date"}"""

                fun contacts(id: String) {
                    val peer = """{"id":"a","screen_name":"A"}"""
                    val thread = """{"user":$peer,"unread_count":1,"last_message":${entry(id)}}"""
                    server.enqueue(MockResponse().setBody("""{"ok":1,"data":[$thread]}"""))
                }

                suspend fun history(id: String): List<com.weiboreopen.core.DirectMessageEntry> {
                    server.enqueue(MockResponse().setBody("""{"ok":1,"data":[${entry(id)}]}"""))
                    return (repository.directMessageHistory("a") as WeiboResult.Success).value
                }
                val summary = com.weiboreopen.core.UnreadSummary(directMessages = 1)
                state.observe(summary)
                contacts("101")
                val first = (repository.directMessageThreads() as WeiboResult.Success).value
                assertEquals(1, state.observe(first).single().unreadCount)
                val firstHistory = history("101")
                assertEquals(0, state.acknowledgeThread("a", firstHistory).directMessages)
                contacts("102")
                val second = (repository.directMessageThreads() as WeiboResult.Success).value
                assertEquals(first.single().updatedAt, second.single().updatedAt)
                assertEquals(1, state.observe(second).single().unreadCount)
                assertEquals(1, state.observe(summary).directMessages)
                assertEquals(1, state.acknowledgeThread("a", firstHistory).directMessages)
                assertEquals(0, state.acknowledgeThread("a", history("102")).directMessages)
                assertEquals(0, state.observe(second).single().unreadCount)
                assertEquals(0, state.observe(summary).directMessages)
            }
        }

    @Test
    fun isolatedMessageReadScopesAreIndependentAndPersistWithinOneScenario() {
        val scenarioA = "00000000000000000000000000000001"
        val scenarioB = "00000000000000000000000000000002"
        val scopeA = messageReadScopeFor("loopback-isolated", scenarioA)
        val scopeB = messageReadScopeFor("loopback-isolated", scenarioB)
        val summary = com.weiboreopen.core.UnreadSummary(directMessages = 1, likes = 3)
        val first = LocalMessageReadState(application, scopeA)
        assertEquals(summary, first.observe(summary))
        assertEquals(0, first.acknowledge().total)
        assertEquals(0, LocalMessageReadState(application, scopeA).observe(summary).total)
        assertEquals(summary, LocalMessageReadState(application, scopeB).observe(summary))
        assertEquals("weibo-online", messageReadScopeFor("weibo-online", scenarioA))
        assertEquals("loopback-isolated", messageReadScopeFor("loopback-isolated", "invalid"))
    }

    @Test
    fun directOnlyReadRequiresCurrentIdentifiableVersionsAndPreservesResidual() {
        val account = "direct-only-read"
        val initial = com.weiboreopen.core.UnreadSummary(comments = 2, mentions = 1, likes = 3, directMessages = 4)
        val state = LocalMessageReadState(application, account)
        val a =
            com.weiboreopen.core.DirectMessageThread(
                com.weiboreopen.core.Author("a", "A", null),
                "A1",
                java.time.Instant.EPOCH,
                1,
                lastMessageId = "101",
            )
        val b = a.copy(peer = com.weiboreopen.core.Author("b", "B", null), isSubscription = true, lastMessageId = "201")
        val unknown = a.copy(peer = com.weiboreopen.core.Author("c", "C", null), lastMessageId = null)
        val original = listOf(a, b, unknown)
        state.observe(initial)
        assertFalse(state.acknowledgeDirectMessages(original))
        state.observe(original)
        state.invalidateDirectObservation()
        assertFalse(state.acknowledgeDirectMessages(original))
        val newer = listOf(a.copy(lastMessageId = "102"), b, unknown)
        state.observe(newer)
        assertFalse(state.acknowledgeDirectMessages(original))
        assertEquals(initial, state.summary)
        assertTrue(state.acknowledgeDirectMessages(newer))
        assertEquals(initial.copy(directMessages = 2), state.summary)
        assertEquals(listOf(0, 0, 1), state.visibleThreads(newer).map { it.unreadCount })
        val reopened = LocalMessageReadState(application, account)
        assertEquals(initial.copy(directMessages = 2), reopened.observe(initial))
        assertEquals(listOf(0, 0, 1), reopened.observe(newer).map { it.unreadCount })
        val next = listOf(newer[0].copy(lastMessageId = "103"), b, unknown)
        assertEquals(listOf(1, 0, 1), reopened.observe(next).map { it.unreadCount })
        assertEquals(initial.copy(directMessages = 3), reopened.summary)
        val other = LocalMessageReadState(application, "direct-only-other")
        assertEquals(initial, other.observe(initial))
        assertEquals(listOf(1, 1, 1), other.observe(next).map { it.unreadCount })
        reopened.observe(initial.copy(directMessages = 5))
        assertFalse(reopened.acknowledgeDirectMessages(next))
    }

    @Test
    fun singleConversationReadOnlyAcknowledgesObservedVersionAndAccount() {
        val a =
            com.weiboreopen.core.DirectMessageThread(
                com.weiboreopen.core.Author("a", "A", null),
                "A1",
                java.time.Instant.EPOCH,
                2,
            )
        val b =
            com.weiboreopen.core.DirectMessageThread(
                com.weiboreopen.core.Author("b", "B", null),
                "B1",
                java.time.Instant.EPOCH,
                1,
            )
        val initial = com.weiboreopen.core.UnreadSummary(comments = 2, directMessages = 3)
        val state = LocalMessageReadState(application, "single-read")
        state.observe(initial)
        state.observe(listOf(a, b))
        assertEquals(initial, state.acknowledgeThread("a", emptyList()))
        val a1 = com.weiboreopen.core.DirectMessageEntry("a1", "a", "A1", java.time.Instant.EPOCH, false)
        assertEquals(initial, state.acknowledgeThread("b", listOf(a1)))
        assertEquals(initial.copy(directMessages = 1), state.acknowledgeThread("a", listOf(a1)))
        assertEquals(listOf(0, 1), state.visibleThreads(listOf(a, b)).map { it.unreadCount })
        val reopened = LocalMessageReadState(application, "single-read")
        assertEquals(1, reopened.observe(initial).directMessages)
        assertEquals(listOf(0, 1), reopened.observe(listOf(a, b)).map { it.unreadCount })
        val a2 = a.copy(lastText = "A2", updatedAt = java.time.Instant.ofEpochSecond(1), unreadCount = 3)
        val updated = initial.copy(directMessages = 4)
        reopened.observe(updated)
        assertEquals(listOf(3, 1), reopened.observe(listOf(a2, b)).map { it.unreadCount })
        assertEquals(updated, reopened.summary)
        assertEquals(updated, reopened.acknowledgeThread("a", listOf(a1)))
        val a2Entry = a1.copy(id = "a2", text = "A2", createdAt = a2.updatedAt)
        assertEquals(1, reopened.acknowledgeThread("a", listOf(a2Entry)).directMessages)
        val a3 = a2.copy(lastText = "A3", updatedAt = java.time.Instant.ofEpochSecond(2), unreadCount = 1)
        reopened.observe(initial.copy(directMessages = 2))
        assertEquals(listOf(1, 1), reopened.observe(listOf(a3, b)).map { it.unreadCount })
        assertEquals(2, reopened.summary.directMessages)
        assertEquals(2, reopened.observe(initial.copy(directMessages = 2)).directMessages)
        assertEquals(2, reopened.summary.comments)
        val other = LocalMessageReadState(application, "single-read-other")
        assertEquals(initial, other.observe(initial))
        assertEquals(listOf(2, 1), other.observe(listOf(a, b)).map { it.unreadCount })
    }

    @Test
    fun serverConfirmedEmptyOfficialThreadClearsUnreadAndReappearsOnUpdate() {
        val official =
            com.weiboreopen.core.DirectMessageThread(
                com.weiboreopen.core.Author("hot-brief", "热搜简报", null),
                "http://t.cn/AXQUCKkG",
                java.time.Instant.ofEpochSecond(1_765_757_100L),
                unreadCount = 4,
            )
        val initial = com.weiboreopen.core.UnreadSummary(directMessages = 4)
        val state = LocalMessageReadState(application, "official-empty-read")
        state.observe(initial)
        state.observe(listOf(official))
        assertEquals(initial, state.acknowledgeThread("hot-brief", emptyList()))
        assertEquals(
            0,
            state
                .acknowledgeThread("hot-brief", emptyList(), fallbackThread = official, serverConfirmedEmpty = true)
                .directMessages,
        )
        assertEquals(0, state.visibleThreads(listOf(official)).single().unreadCount)

        val reopened = LocalMessageReadState(application, "official-empty-read")
        assertEquals(0, reopened.observe(initial).directMessages)
        assertEquals(0, reopened.observe(listOf(official)).single().unreadCount)

        val newer = official.copy(updatedAt = official.updatedAt?.plusSeconds(3600), unreadCount = 2)
        assertEquals(2, reopened.observe(listOf(newer)).single().unreadCount)
        assertEquals(2, reopened.observe(com.weiboreopen.core.UnreadSummary(directMessages = 2)).directMessages)

        // Cached fallback thread before network contacts.json arrives still clears unread cleanly.
        val cachedOnly = LocalMessageReadState(application, "official-empty-cached")
        cachedOnly.observe(initial)
        assertEquals(
            0,
            cachedOnly
                .acknowledgeThread("hot-brief", emptyList(), fallbackThread = official, serverConfirmedEmpty = true)
                .directMessages,
        )
        assertEquals(0, cachedOnly.observe(listOf(official)).single().unreadCount)
    }
}
