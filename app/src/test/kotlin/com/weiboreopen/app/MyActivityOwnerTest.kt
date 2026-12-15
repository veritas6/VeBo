package com.weiboreopen.app

import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.SentCommentEntity
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.favorites
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MyActivityOwnerTest {
    @Test
    fun likesPaginationAndErrorRecoveryUseActualAjaxResponses() =
        runBlocking {
            MockWebServer().use { server ->
                val api = WeiboAjaxClient(server.url("/").toString().trimEnd('/'), allowLoopback = true)
                val owner = MyActivityOwner({ _, _ -> flowOf(emptyList()) }) { api.userLikedStatuses("6005", it) }
                server.enqueue(MockResponse().setBody("""{"ok":0,"msg":"synthetic failure"}"""))
                owner.load(SavedTab.Likes, false)
                assertNotNull(owner.error)
                assertFalse(owner.loading)
                server.enqueue(
                    MockResponse().setBody(
                        """{"ok":1,"data":{"statuses":[{"id":1001,"text_raw":"first"}],"next_page":2}}""",
                    ),
                )
                owner.load(SavedTab.Likes, false)
                assertNull(owner.error)
                assertTrue(owner.hasMore)
                assertEquals(listOf("1001"), owner.posts.map { it.id })
                server.enqueue(MockResponse().setBody("""{"ok":0,"msg":"synthetic failure"}"""))
                owner.load(SavedTab.Likes, true)
                assertNotNull(owner.error)
                assertEquals(listOf("1001"), owner.posts.map { it.id })
                server.enqueue(
                    MockResponse().setBody(
                        """{"ok":1,"data":{"statuses":[{"id":1002,"text_raw":"second"}],"next_page":0}}""",
                    ),
                )
                owner.load(SavedTab.Likes, true)
                assertFalse(owner.hasMore)
                assertEquals(listOf("1001", "1002"), owner.posts.map { it.id })
                assertEquals("1", server.takeRequest().requestUrl?.queryParameter("page"))
                assertEquals("1", server.takeRequest().requestUrl?.queryParameter("page"))
                assertEquals("2", server.takeRequest().requestUrl?.queryParameter("page"))
                assertEquals("2", server.takeRequest().requestUrl?.queryParameter("page"))
            }
        }

    @Test
    fun switchingSourcesRetainsLoadedPagesAndQueries() =
        runBlocking {
            MockWebServer().use { server ->
                val api = WeiboAjaxClient(server.url("/").toString().trimEnd('/'), allowLoopback = true)
                val payloads = WeiboPayloads()
                val favorites =
                    MyActivityOwner({ _, _ -> flowOf(emptyList()) }) { page ->
                        when (val result = api.favorites(page)) {
                            is ApiResult.Success -> WeiboResult.Success(payloads.favorites(result.payload))
                            else -> null
                        }
                    }
                val likes = MyActivityOwner({ _, _ -> flowOf(emptyList()) }) { api.userLikedStatuses("6005", it) }
                val comments =
                    MyActivityOwner({ query, _ ->
                        flowOf(listOf(SentCommentEntity("1", "1001", "comment", 1)).filter { it.text.contains(query) })
                    }) { error("comments must not read the network") }
                server.enqueue(
                    MockResponse().setBody(
                        """{"ok":1,"data":{"favorites":[{"status":{"id":1001}}],"next_page":2}}""",
                    ),
                )
                favorites.ensureLoaded(SavedTab.Favorites)
                server.enqueue(
                    MockResponse().setBody(
                        """{"ok":1,"data":{"favorites":[{"status":{"id":1002}}],"next_page":0}}""",
                    ),
                )
                favorites.load(SavedTab.Favorites, true)
                favorites.query = "second"
                server.enqueue(
                    MockResponse().setBody("""{"ok":1,"data":{"statuses":[{"id":1003}],"next_page":0}}"""),
                )
                likes.ensureLoaded(SavedTab.Likes)
                comments.observeComments("comment", comments.commentLimit)
                favorites.ensureLoaded(SavedTab.Favorites)
                assertEquals(listOf("1001", "1002"), favorites.posts.map { it.id })
                assertEquals("second", favorites.query)
                assertEquals(listOf("1003"), likes.posts.map { it.id })
                assertEquals(listOf("1001"), comments.comments.map { it.statusId })
                assertEquals(3, server.requestCount)
            }
        }
}
