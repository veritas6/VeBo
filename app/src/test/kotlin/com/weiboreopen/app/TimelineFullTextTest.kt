package com.weiboreopen.app

import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.Author
import com.weiboreopen.core.PostDetails
import com.weiboreopen.core.Status
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineFullTextTest {
    private val excerpt =
        Status(
            "post",
            "short",
            Author("author", "作者", null),
            "摘要",
            null,
            PostDetails(true, AdSignals(false, null, null, null, false, false), false, false),
            emptyList(),
            null,
            editCount = 2,
        )
    private val full = excerpt.copy(text = "完整正文", details = excerpt.details.copy(isLongTextExpanded = true))

    @Test
    fun automaticExpansionAcceptsOnlyMatchingFullTextAndRespectsManualCollapse() =
        runBlocking {
            val state = TimelineTextState(expandByDefault = true)
            for (invalid in listOf(null, excerpt, full.copy(editCount = 1), full.copy(id = "other"))) {
                state.readCache(excerpt) { invalid }
                assertNull(state.fullText)
                assertFalse(state.failed)
            }
            state.readCache(excerpt) { full }
            assertEquals("完整正文", state.fullText?.text)
            state.toggle(excerpt) { error("cached") }
            state.readCache(excerpt) { error("collapsed") }
            assertFalse(state.expanded)
            state.toggle(excerpt) { error("already loaded") }
            assertTrue(state.expanded)
        }

    @Test
    fun duplicateTapsAndLateCacheMissDoNotOverwriteExplicitRequest() =
        runBlocking {
            val state = TimelineTextState(expandByDefault = true)
            val cache = CompletableDeferred<Status?>()
            val network = CompletableDeferred<Status?>()
            val pendingCache =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    state.readCache(excerpt) { cache.await() }
                }
            val pendingTap =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    state.toggle(excerpt) { network.await() }
                }
            assertTrue(state.loading)
            state.toggle(excerpt) { error("duplicate") }
            network.complete(full)
            pendingTap.join()
            cache.complete(null)
            pendingCache.join()
            assertFalse(state.loading)
            assertEquals(full, state.fullText)
        }

    @Test
    fun failuresRequireAnotherTapAndLocalContentNeverRequestsFullText() =
        runBlocking {
            val state = TimelineTextState(expandByDefault = false)
            state.readCache(excerpt) { error("disabled") }
            state.toggle(excerpt) { full.copy(editCount = 1) }
            assertTrue(state.failed)
            assertFalse(state.expanded)
            state.toggle(excerpt) { full }
            assertFalse(state.failed)
            assertEquals(full, state.fullText)
            for (local in listOf(full, excerpt.copy(details = excerpt.details.copy(isLongText = false)))) {
                val localState = TimelineTextState(expandByDefault = false)
                localState.toggle(local) { error("local") }
                assertTrue(localState.expanded)
                localState.toggle(local) { error("local") }
                assertFalse(localState.expanded)
            }
        }
}
