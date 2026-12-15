package com.weiboreopen.app

import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OfflineLongTextCacheTest {
    @Test
    fun offlineDetailReopenByMblogIdReturnsCachedLongText() =
        runBlocking {
            val context = RuntimeEnvironment.getApplication()
            val dbName = "offline-longtext-${UUID.randomUUID()}.db"
            val database = WeiboDatabase.open(context, dbName)
            try {
                MockWebServer().use { server ->
                    val origin = "http://127.0.0.1:${server.port}"
                    val repository =
                        WeiboRepository(
                            WeiboAjaxClient(origin, allowLoopback = true),
                            database,
                            WeiboPayloads(origin),
                        )
                    server.enqueue(
                        MockResponse().setBody(
                            """
                            {"ok":1,"id":"500001","mblogid":"ObDistinctMblog","isLongText":true,
                             "text_raw":"short excerpt","user":{"id":"9","screen_name":"Author"}}
                            """.trimIndent(),
                        ),
                    )
                    server.enqueue(
                        MockResponse().setBody("""{"ok":1,"data":{"longTextContent":"expanded full longtext body"}}"""),
                    )

                    val online = repository.detail("ObDistinctMblog", cacheId = "500001") as WeiboResult.Success
                    assertEquals("expanded full longtext body", online.value.text)
                    assertTrue(online.value.details.isLongTextExpanded)

                    server.shutdown()
                    val offline = repository.detail("ObDistinctMblog", cacheId = "500001")
                    assertTrue("Expected Success but got $offline", offline is WeiboResult.Success)
                    val cached = (offline as WeiboResult.Success).value
                    assertEquals("500001", cached.id)
                    assertEquals("expanded full longtext body", cached.text)
                    assertTrue(cached.details.isLongTextExpanded)
                }
            } finally {
                database.close()
                context.deleteDatabase(dbName)
            }
        }
}
