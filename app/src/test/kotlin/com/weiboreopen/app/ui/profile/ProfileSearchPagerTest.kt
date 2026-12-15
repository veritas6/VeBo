package com.weiboreopen.app.ui.profile

import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.Author
import com.weiboreopen.core.FeedPage
import com.weiboreopen.core.PostDetails
import com.weiboreopen.core.Status
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

class ProfileSearchPagerTest {
    @Test
    fun oldAuthorSameTermCannotReplaceNewAuthorsResultsOrNextPage() = verifyLate("6005", "same", "6003", "same")

    @Test
    fun oldTermSameAuthorCannotReplaceNewTermsResultsOrNextPage() = verifyLate("6005", "old", "6005", "new")

    private fun verifyLate(
        oldUid: String,
        oldTerm: String,
        newUid: String,
        newTerm: String,
    ) {
        val requests = mutableMapOf<Triple<String, String, Int>, Continuation<WeiboResult<FeedPage>>>()
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        try {
            val pager =
                ProfileSearchPager(scope) { uid, term, page ->
                    // Deliberately non-cooperative transport: deliver an already in-flight response even after cancel.
                    suspendCoroutine { requests[Triple(uid, term, page)] = it }
                }
            pager.submit(oldUid, oldTerm)
            val old = requests.getValue(Triple(oldUid, oldTerm, 1))
            pager.submit(newUid, newTerm)
            requests.getValue(Triple(newUid, newTerm, 1)).resume(success(newUid, "new-first", 2))
            assertEquals(listOf("new-first"), pager.timeline.items.map { it.id })
            assertTrue(pager.timeline.hasMore)
            old.resume(success(oldUid, "obsolete", null))
            assertEquals(newTerm, pager.query)
            assertEquals(listOf("new-first"), pager.timeline.items.map { it.id })
            assertTrue(pager.timeline.hasMore)
            pager.loadMore()
            requests.getValue(Triple(newUid, newTerm, 2)).resume(success(newUid, "new-second", null))
            assertEquals(listOf("new-first", "new-second"), pager.timeline.items.map { it.id })
            assertFalse(pager.timeline.hasMore)
        } finally {
            scope.cancel()
        }
    }

    private fun success(
        uid: String,
        id: String,
        next: Int?,
    ): WeiboResult<FeedPage> =
        WeiboResult.Success(
            FeedPage(
                listOf(
                    Status(
                        id,
                        id,
                        Author(uid, "合成作者", null),
                        id,
                        null,
                        PostDetails(false, AdSignals(false, null, null, null, false, false), false, false),
                        emptyList(),
                        null,
                    ),
                ),
                null,
                next,
            ),
        )
}
