package com.weiboreopen.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DetailResponseHoldTest {
    @Test
    fun onlySuccessfulTargetRetryAwaitsExplicitRelease() =
        runBlocking {
            val held = CompletableDeferred<Unit>()
            val root = File("../fixtures/sanitized")
            LoopbackFixtureServer(onDiagnostic = {
                if (it == "repost_retry_hold=started") held.complete(Unit)
            }) { path -> root.resolve(path).readBytes() }.use { server ->
                val repository = SocialRepository(WeiboAjaxClient(server.origin, allowLoopback = true))
                val client = OkHttpClient()
                val release = releaseRequest(server)
                assertEquals(404, client.newCall(release).execute().use { it.code })
                server.configureDetailPages(true)
                server.failOnce("detail-reposts-2-held")
                assertTrue(repository.statusReposts("1004", 2) is WeiboResult.Success)
                assertTrue(repository.statusReposts("1005", 1) is WeiboResult.Success)
                assertTrue(repository.statusReposts("1005", 2) is WeiboResult.Failure)
                assertFalse(held.isCompleted)
                val retry = async { repository.statusReposts("1005", 2) }
                withTimeout(5_000) { held.await() }
                assertFalse(retry.isCompleted)
                assertEquals(200, client.newCall(release).execute().use { it.code })
                val actual = (retry.await() as WeiboResult.Success).value
                assertEquals((8411..8414).map(Int::toString), actual.posts.map(Status::id))
                assertEquals(404, client.newCall(release).execute().use { it.code })
            }
        }

    @Test
    fun onlyHotRootCursorRetryAwaitsExplicitRelease() =
        runBlocking {
            val held = CompletableDeferred<Unit>()
            val root = File("../fixtures/sanitized")
            LoopbackFixtureServer(onDiagnostic = {
                if (it == "comment_retry_hold=started") held.complete(Unit)
            }) { path -> root.resolve(path).readBytes() }.use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val client = OkHttpClient()
                val release = releaseRequest(server)
                assertEquals(404, client.newCall(release).execute().use { it.code })
                server.configureDetailPages(true)
                server.failOnce("detail-comments-hot-2-held")
                assertTrue(api.comments("1004", "6004", maxId = "8520") is ApiResult.Success)
                assertTrue(
                    api.comments("1005", "6005", maxId = "8503", order = CommentOrder.Latest) is ApiResult.Success,
                )
                assertTrue(api.comments("1005", "6005") is ApiResult.Success)
                assertTrue(api.comments("1005", "6005", maxId = "8520") is ApiResult.Failure)
                assertFalse(held.isCompleted)
                val retry = async { api.comments("1005", "6005", maxId = "8520") }
                withTimeout(5_000) { held.await() }
                assertFalse(retry.isCompleted)
                assertEquals(200, client.newCall(release).execute().use { it.code })
                val actual = WeiboPayloads(server.origin).comments(retry.await().payload())
                assertEquals(listOf("8521", "8522"), actual.comments.map(Comment::id))
                assertEquals(404, client.newCall(release).execute().use { it.code })
            }
        }

    @Test
    fun notificationStatusHoldIsOnlyForFirstSuccessfulTargetRead() =
        runBlocking {
            val held = CompletableDeferred<Unit>()
            val root = File("../fixtures/sanitized")
            LoopbackFixtureServer(onDiagnostic = {
                if (it == "notification_status_retry_hold=started") held.complete(Unit)
            }) { path -> root.resolve(path).readBytes() }.use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val client = OkHttpClient()
                val release = releaseRequest(server)
                server.failOnce("notifications-target-held")
                assertTrue(api.refreshVideoUrls("1005") is ApiResult.Success)
                assertFalse(held.isCompleted)
                server.configureDetailPages(true)
                assertTrue(api.refreshVideoUrls("1004") is ApiResult.Success)
                assertFalse(held.isCompleted)
                val target = async { api.refreshVideoUrls("1005") }
                withTimeout(5_000) { held.await() }
                assertFalse(target.isCompleted)
                assertEquals(200, client.newCall(release).execute().use { it.code })
                assertTrue(target.await() is ApiResult.Success)
                assertEquals(404, client.newCall(release).execute().use { it.code })
                assertTrue(api.refreshVideoUrls("1005") is ApiResult.Success)
            }
        }

    @Test
    fun onlyFirstCommentsPageHoldsLongNotificationResponse() =
        runBlocking {
            val held = CompletableDeferred<Unit>()
            val root = File("../fixtures/sanitized")
            LoopbackFixtureServer(onDiagnostic = {
                if (it == "notification_first_retry_hold=started") held.complete(Unit)
            }) { path -> root.resolve(path).readBytes() }.use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val repository = SocialRepository(api)
                val client = OkHttpClient()
                val release = releaseRequest(server)
                server.configureDetailPages(true)
                server.failOnce("notifications-author-return-held")
                assertTrue(repository.notifications(MessageCategory.Mentions) is WeiboResult.Success)
                assertFalse(held.isCompleted)
                val target = async { repository.notifications(MessageCategory.Comments) }
                withTimeout(5_000) { held.await() }
                assertFalse(target.isCompleted)
                assertEquals(200, client.newCall(release).execute().use { it.code })
                val page = (target.await() as WeiboResult.Success).value
                assertEquals((9001..9016).map(Int::toString), page.items.map(NotificationItem::id))
                assertEquals(404, client.newCall(release).execute().use { it.code })
                assertTrue(repository.notifications(MessageCategory.Comments) is WeiboResult.Success)
            }
        }

    private fun releaseRequest(server: LoopbackFixtureServer) =
        Request
            .Builder()
            .url("${server.origin}/fixture/detail/release")
            .post(ByteArray(0).toRequestBody())
            .build()
}
