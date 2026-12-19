package com.weiboreopen.core

import com.weiboreopen.testing.forAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Permanent invariant & property tests for INV-02 (read-after-write),
 * INV-03 (edit monotonicity), and INV-04 (numeric ID canonicalization).
 */
class SchedulerAndCacheInvariantsPropertyTest {
    @Test
    fun `INV-02 post-write GET never coalesces with an in-flight pre-write GET`() =
        runBlocking {
            val firstStarted = CountDownLatch(1)
            val releaseFirst = CountDownLatch(1)
            val getCount = AtomicInteger(0)
            MockWebServer().use { server ->
                server.dispatcher =
                    object : Dispatcher() {
                        override fun dispatch(request: RecordedRequest): MockResponse =
                            when {
                                request.method == "GET" && request.path == "/ajax/statuses/show?id=10" -> {
                                    val seq = getCount.incrementAndGet()
                                    if (seq == 1) {
                                        firstStarted.countDown()
                                        check(releaseFirst.await(LATCH_TIMEOUT_SEC, TimeUnit.SECONDS))
                                        MockResponse().setBody("""{"ok":1,"id":"10","text_raw":"before-write"}""")
                                    } else {
                                        MockResponse().setBody("""{"ok":1,"id":"10","text_raw":"after-write"}""")
                                    }
                                }
                                request.method == "POST" -> MockResponse().setBody("""{"ok":1}""")
                                else -> MockResponse().setResponseCode(HTTP_NOT_FOUND)
                            }
                    }
                val api = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
                val firstRead = async(Dispatchers.IO) { api.show("10") }
                assertTrue(firstStarted.await(LATCH_TIMEOUT_SEC, TimeUnit.SECONDS))
                val writeResult = withTimeout(OP_TIMEOUT_MS) { api.write("10", WriteAction.Like, true) }
                assertTrue(writeResult is ApiResult.Success)
                val secondRead = withTimeout(OP_TIMEOUT_MS) { api.show("10") }
                releaseFirst.countDown()
                val firstResult = withTimeout(OP_TIMEOUT_MS) { firstRead.await() }
                assertTrue(firstResult is ApiResult.Success)
                assertTrue(secondRead is ApiResult.Success)
                assertEquals(EXPECTED_GETS, getCount.get())
                assertEquals(
                    "after-write",
                    (secondRead as ApiResult.Success).payload.fields.text("text_raw"),
                )
            }
        }

    @Test
    fun `INV-03 cached newer edit revision is never downgraded by older timeline pages`() {
        forAll(
            name = "INV-03.monotonic-edit-revision",
            seed = SEED_INV_03,
            trials = TRIALS,
            generate = { random ->
                val baseId = random.nextLong(MIN_STATUS_ID, MAX_STATUS_ID).toString()
                val leadingZeros = "0".repeat(random.nextInt(0, MAX_LEADING_ZEROS))
                val cachedEdit = random.nextInt(1, MAX_EDIT_COUNT)
                val incomingEdit = random.nextInt(0, cachedEdit + EXTRA_EDIT_HEADROOM)
                RevisionCase(baseId, leadingZeros + baseId, cachedEdit, incomingEdit, random.nextBoolean())
            },
        ) { sample ->
            val cached = sampleStatus(sample.canonicalId, sample.cachedEdit, "v${sample.cachedEdit}", sample.isLong)
            val incoming = sampleStatus(sample.aliasId, sample.incomingEdit, "v${sample.incomingEdit}", sample.isLong)
            val merged = incoming.withCachedLongText(cached)
            val expectedMinEdit = maxOf(sample.cachedEdit, sample.incomingEdit)
            assertEquals(expectedMinEdit, merged.editCount)
            if (sample.cachedEdit > sample.incomingEdit) {
                assertEquals(cached.text, merged.text)
            }
        }
    }

    @Test
    fun `INV-04 numeric alias IDs canonicalize identically across entity persistence`() {
        forAll(
            name = "INV-04.canonical-numeric-id-persistence",
            seed = SEED_INV_04,
            trials = TRIALS,
            generate = { random ->
                val num = random.nextLong(MIN_STATUS_ID, MAX_STATUS_ID)
                val padA = "0".repeat(random.nextInt(0, MAX_LEADING_ZEROS))
                val padB = "0".repeat(random.nextInt(0, MAX_LEADING_ZEROS))
                Triple(num.toString(), "$padA$num", "$padB$num")
            },
        ) { (canonical, idA, idB) ->
            val entityA = sampleStatus(idA, 1, "textA", false).toEntity()
            val entityB = sampleStatus(idB, 1, "textB", false).toEntity()
            assertEquals(canonical, entityA.id)
            assertEquals(canonical, entityB.id)
            assertEquals(canonical, entityA.toStatus().id)
            assertEquals(canonical, entityB.toStatus().id)
        }
    }

    private fun sampleStatus(
        id: String,
        editCount: Int,
        text: String,
        isLong: Boolean,
    ): Status =
        Status(
            id = id,
            mblogId = "M_${id.trimStart('0').ifEmpty { "0" }}",
            author = Author("u1", "作者", null),
            text = text,
            createdAt = null,
            details =
                PostDetails(
                    isLongText = isLong,
                    ads = AdSignals(false, null, null, null, false, false),
                    favorited = null,
                    liked = null,
                    isLongTextExpanded = isLong && editCount > 0,
                ),
            media = emptyList(),
            repost = null,
            editCount = editCount,
            textIsRaw = true,
        )

    private data class RevisionCase(
        val canonicalId: String,
        val aliasId: String,
        val cachedEdit: Int,
        val incomingEdit: Int,
        val isLong: Boolean,
    )

    private companion object {
        const val LATCH_TIMEOUT_SEC = 5L
        const val OP_TIMEOUT_MS = 5_000L
        const val HTTP_NOT_FOUND = 404
        const val EXPECTED_GETS = 2
        const val SEED_INV_03 = 2026121903L
        const val SEED_INV_04 = 2026121904L
        const val TRIALS = 250
        const val MIN_STATUS_ID = 1L
        const val MAX_STATUS_ID = 9_999_999_999L
        const val MAX_LEADING_ZEROS = 5
        const val MAX_EDIT_COUNT = 20
        const val EXTRA_EDIT_HEADROOM = 5
    }
}
