package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MessagePayloadContractTest {
    @Test
    fun notificationEmptyArraysAreDistinctFromUnknownOrIncompleteResponses() =
        runBlocking {
            MockWebServer().use { server ->
                val repository = SocialRepository(WeiboAjaxClient(server.url("/").toString(), allowLoopback = true))
                for (category in listOf(MessageCategory.Comments, MessageCategory.Mentions, MessageCategory.Likes)) {
                    for (body in listOf("""{"ok":1,"data":[]}""", """{"ok":1,"data":{"list":[],"max_id":"0"}}""")) {
                        server.enqueue(json(body))
                        assertEquals(NotificationPage(emptyList(), null), repository.notifications(category).value())
                    }
                    for (body in unknownPages) {
                        server.enqueue(json(body))
                        val outcome = repository.notifications(category, "cursor-next")
                        assertTrue("$category must reject $body", outcome is WeiboResult.Failure)
                    }
                }
            }
        }

    @Test
    fun notificationBodyAndQuoteRespectTheirOwnSourceFields() =
        runBlocking {
            MockWebServer().use { server ->
                val repository = SocialRepository(WeiboAjaxClient(server.url("/").toString(), allowLoopback = true))
                server.enqueue(json(notificationSources))
                val page = repository.notifications(MessageCategory.Comments).value()
                assertEquals(listOf("9001", "9002", "9003"), page.items.map(NotificationItem::id))
                assertEquals(listOf("1005", "1004", "1000"), page.items.map(NotificationItem::targetStatusId))
                assertEquals(listOf(RAW, RENDERED, RENDERED), page.items.map(NotificationItem::text))
                assertEquals(listOf(RENDERED, RAW, RENDERED), page.items.map(NotificationItem::targetText))
            }
        }

    @Test
    fun revisionsRespectSourceAndKeepVersionAndTime() =
        runBlocking {
            MockWebServer().use { server ->
                val repository = SocialRepository(WeiboAjaxClient(server.url("/").toString(), allowLoopback = true))
                server.enqueue(
                    json(
                        """{"ok":1,"data":{"revisions":[
                            {"version":1,"text":"$RAW","edited_at":"Mon Nov 23 09:20:00 +0800 2026"},
                            {"version":2,"text_raw":"$RAW","text":"wrong fallback",
                            "edited_at":"Mon Nov 23 09:21:00 +0800 2026"}]}}""",
                    ),
                )
                val page = repository.statusEditHistory("1005").value()
                val request = server.takeRequest()
                assertEquals("/ajax/statuses/editHistory", request.requestUrl?.encodedPath)
                assertEquals("1005", request.requestUrl?.queryParameter("mid"))
                assertEquals("1", request.requestUrl?.queryParameter("page"))
                assertEquals(null, request.requestUrl?.queryParameter("id"))
                val revisions = page.revisions
                assertEquals(listOf(1, 2), revisions.map(StatusEditRevision::version))
                assertEquals(listOf(RENDERED, RAW), revisions.map(StatusEditRevision::text))
                assertEquals(
                    listOf(Instant.parse("2026-11-23T01:20:00Z"), Instant.parse("2026-11-23T01:21:00Z")),
                    revisions.map(StatusEditRevision::editedAt),
                )
            }
        }

    @Test
    fun editHistoryParsesOfficialWeiboSchemaPaginationVisibilityAndRejectsMalformedPayload() =
        runBlocking {
            MockWebServer().use { server ->
                val repository = SocialRepository(WeiboAjaxClient(server.url("/").toString(), allowLoopback = true))
                server.enqueue(
                    json(
                        """{"ok":1,"statuses":[
                            {"text_raw":"最新版正文","created_at":"Sat Dec 19 10:25:00 +0800 2026","history_type":1},
                            {"text":"将微博设为公开","modify_visible_at":"2026-12-19 10:22:00","history_type":2}
                        ],"total":3}""",
                    ),
                )
                server.enqueue(
                    json(
                        """{"ok":1,"statuses":[
                            {"text_raw":"初版正文","created_at":"Sat Dec 19 10:20:00 +0800 2026","history_type":1}
                        ],"total":3}""",
                    ),
                )
                server.enqueue(json("""{"ok":1,"statuses":[],"total":0}"""))
                server.enqueue(json("""{"ok":1,"data":{}}"""))

                val first = repository.statusEditHistory("51234567890", page = 1).value()
                val req1 = server.takeRequest()
                assertEquals("51234567890", req1.requestUrl?.queryParameter("mid"))
                assertEquals("1", req1.requestUrl?.queryParameter("page"))
                assertEquals(2, first.nextPage)
                assertEquals(3, first.total)
                assertEquals(listOf(null, null), first.revisions.map(StatusEditRevision::version))
                assertEquals(listOf("最新版正文", "将微博设为公开"), first.revisions.map(StatusEditRevision::text))
                assertEquals(listOf(false, true), first.revisions.map(StatusEditRevision::isVisibilityChange))
                assertEquals(
                    listOf(Instant.parse("2026-12-19T02:25:00Z"), Instant.parse("2026-12-19T02:22:00Z")),
                    first.revisions.map(StatusEditRevision::editedAt),
                )

                val second = repository.statusEditHistory("51234567890", page = 2).value()
                val req2 = server.takeRequest()
                assertEquals("2", req2.requestUrl?.queryParameter("page"))
                assertEquals(listOf("初版正文"), second.revisions.map(StatusEditRevision::text))

                val empty = repository.statusEditHistory("51234567890", page = 1).value()
                assertTrue(empty.revisions.isEmpty())
                assertEquals(null, empty.nextPage)

                val malformed = repository.statusEditHistory("51234567890", page = 1)
                assertTrue(malformed is WeiboResult.Failure)
            }
        }

    @Test
    fun directMessageTextAndEntitiesRemainLiteralAfterJsonDecode() =
        runBlocking {
            MockWebServer().use { server ->
                val repository = SocialRepository(WeiboAjaxClient(server.url("/").toString(), allowLoopback = true))
                server.enqueue(
                    json(
                        """{"ok":1,"data":{"messages":[
                            {"id":9101,"sender_id":6005,"text":"A&lt;br&gt;B &amp;amp; C"},
                            {"id":9102,"sender_id":6005,"text":"$RAW"},
                            {"id":9103,"sender_id":6005,"text_raw":"$RAW","text":"wrong fallback"}]}}""",
                    ),
                )
                val messages = repository.directMessageHistory("6005").value()
                assertEquals(listOf("A&lt;br&gt;B &amp;amp; C", RAW, RAW), messages.map(DirectMessageEntry::text))
            }
        }

    @Test
    fun richMessageKeepsRawContentAndMapsVisibleCharactersToSafeLinks() {
        val raw = """早安🌅<br><a href="http://t.cn/abc?a=1&amp;b=2"><b>今日简报</b></a> &amp; https://example.org/x"""
        val entry = DirectMessageEntry("s", "sender", raw, null, false)
        assertEquals(raw, entry.text)
        assertEquals("早安🌅\n今日简报 & https://example.org/x", entry.displayText)
        assertEquals(
            listOf("今日简报", "https://example.org/x"),
            entry.links.map { entry.displayText.substring(it.start, it.end) },
        )
        assertEquals("https://t.cn/abc?a=1&b=2", entry.links.first().url)
        val lone = entry.copy(text = """<a href='https://t.cn/foo'>打开简报</a>""")
        assertEquals("打开简报", lone.singleLink?.label)
        assertTrue(entry.copy(text = """<a href="javascript:void(0)">不可打开</a>""").links.isEmpty())
        assertEquals("2 < 3 > 1", entry.copy(text = "2 < 3 > 1").displayText)
    }

    private fun json(body: String): MockResponse =
        MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun directMessageHistoryAcceptsWebImRowsAndNestedSender() =
        runBlocking {
            MockWebServer().use { server ->
                val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                server.enqueue(
                    json(
                        """{"direct_messages":[
                            {"idstr":"9101","sender":{"idstr":"6005"},"text":"first","from_self":true},
                            {"id":9102,"sender_id":6006,"text":"second","from_self":false}]}""",
                    ),
                )
                val messages = api.directMessageHistory("6006", null).value()
                assertEquals(listOf("9101", "9102"), messages.map(DirectMessageEntry::id))
                assertEquals(listOf("6005", "6006"), messages.map(DirectMessageEntry::senderId))
                assertEquals(listOf(true, false), messages.map(DirectMessageEntry::fromSelf))
                assertEquals("/ajax/direct_messages/conversation?uid=6006", server.takeRequest().path)
            }
        }

    @Test
    fun webImContactsKeepPeerRelationshipAndLastMessageIdentity() {
        val body =
            WeiboJson.parseToJsonElement(
                """{"contacts":[
                    {"user":{"idstr":"6006","screen_name":"合成用户","following":true,"follow_me":1,
                    "verified":true,"verified_type":0,"verified_type_ext":9},
                    "last_message":{"idstr":"9102","text":"last message"},"unread_count":2}]}""",
            )
        val thread = requireNotNull(SocialPayloads(null).threads(body)).single()
        assertEquals("6006", thread.peer.id)
        assertTrue(thread.peer.isMutualFollow)
        assertEquals(9, thread.peer.verificationTypeExt)
        assertEquals("9102", thread.lastMessageId)
        assertEquals("last message", thread.lastText)
        assertEquals(2, thread.unreadCount)
    }

    @Test
    fun webImConversationUsesKnownOwnerWhenDirectionIsAbsent() {
        val body =
            WeiboJson.parseToJsonElement(
                """{"data":{"own_uid":"6005","direct_messages":[
                    {"id":9101,"sender":{"idstr":"6005"}},
                    {"id":9102,"sender_id":6006},
                    {"id":9103,"sender_id":6005,"from_self":0}]}}""",
            )
        val messages = requireNotNull(SocialPayloads(null).messages(body))
        assertEquals(listOf(true, false, false), messages.map(DirectMessageEntry::fromSelf))
    }

    @Test
    fun mixedWebImPageKeepsValidRowsButNeverConvertsMalformedHistoryToAnEmptyReceipt() {
        val parser = SocialPayloads(null)
        val valid = """{"id":9102,"sender_id":6006,"text":"http://t.cn/fixture"}"""
        val invalid = """{"id":9101,"text":"unattributed"}"""

        fun history(rows: String) = parser.messages(WeiboJson.parseToJsonElement("""{"direct_messages":[$rows]}"""))

        assertEquals(listOf("9102"), history("$invalid,$valid,$valid")?.map { it.id })
        assertEquals(null, history(invalid))
        assertEquals(emptyList<DirectMessageEntry>(), history(""))
        assertEquals(null, history("""{"sender_id":"6006","text":"no id"}"""))
    }

    @Test
    fun serviceLinksRetainOriginalTextAndExcludeUnsafeOrAmbiguousTargets() {
        val entry = DirectMessageEntry("s", "user", " http://t.cn/fixture ", null, false)
        assertEquals("https://t.cn/fixture", entry.singleLink?.url)
        assertEquals("http://t.cn/fixture", entry.singleLink?.label)
        assertEquals(" http://t.cn/fixture ", entry.text)
        val mixed = entry.copy(text = "见 https://example.org/a(b)，还有 http://t.cn/test。")
        assertEquals(null, mixed.singleLink)
        assertEquals(listOf("https://example.org/a(b)", "https://t.cn/test"), mixed.links.map { it.url })
        assertTrue(entry.copy(text = "javascript:void(0) https://user@t.cn/fixture").links.isEmpty())
        assertEquals("https://t.cn.example/x", entry.copy(text = "https://t.cn.example/x").singleLink?.label)
    }

    @Test
    fun messageTokensKeepDisplayOffsetsAndRespectEmbeddedLinks() {
        val raw = """🌅[笑cry] @小明 #早安# <a href="https://t.cn/x">@标题</a> https://example.org/#a#"""
        val entry = DirectMessageEntry("s", "user", raw, null, false)
        assertEquals(listOf("[笑cry]", "@小明", "#早安#"), entry.tokens.map { it.text })
        entry.tokens.forEach { assertEquals(it.text, entry.displayText.substring(it.start, it.end)) }
        assertEquals("@标题", entry.links.first().label)
        assertEquals(raw, entry.text)
    }

    @Test
    fun webImSendRequiresAnAcknowledgementAndHonorsBusinessRejection() {
        val parser = SocialPayloads(null)
        val created = parser.sentMessage(WeiboJson.parseToJsonElement("""{"data":{"message":{"idstr":"9102"}}}"""))
        assertTrue(created.success)
        assertEquals("9102", created.id)
        assertTrue(parser.sentMessage(WeiboJson.parseToJsonElement("""{"success":true}""")).success)
        val rejected =
            listOf(
                """{}""",
                """{"id":"0"}""",
                """{"ok":0,"data":{"message":{"idstr":"9102"}}}""",
                """{"success":true,"data":{"error_code":12}}""",
                """{"error":"rejected","id":9102}""",
                """{"ok":1,"data":{"direct_message":{},"message":{"id":42,"ok":0}}}""",
            )
        rejected.forEach { assertFalse(parser.sentMessage(WeiboJson.parseToJsonElement(it)).success) }
    }

    private fun <T> WeiboResult<T>.value(): T = (this as WeiboResult.Success).value

    private companion object {
        const val RAW = "A<br>B &amp; C"
        const val RENDERED = "A\nB & C"
        val unknownPages =
            listOf(
                """{"ok":1,"data":{"new_shape":[]}}""",
                """{"ok":1,"data":{"list":{}}}""",
                """{"ok":1,"data":{"list":[{"id":9001}]}}""",
                """{"ok":1,"data":{"list":[{"id":9001,"user":{"id":6005,"screen_name":"合成"}},{}]}}""",
            )
        val notificationSources =
            """{"ok":1,"data":{"list":[
                {"id":9001,"user":{"id":6005,"screen_name":"通知甲"},"text_raw":"$RAW","text":"wrong fallback",
                "status":{"id":1005,"text":"$RAW"}},
                {"id":9002,"user":{"id":6004,"screen_name":"通知乙"},"text":"$RAW",
                "status":{"id":1004,"text_raw":"$RAW","text":"wrong fallback"}},
                {"id":9003,"user":{"id":6003,"screen_name":"通知丙"},"text":"$RAW",
                "status":{"id":1000,"text":"$RAW"}}],"max_id":"0"}}"""
    }
}
