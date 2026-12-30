package com.weiboreopen.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RequestStateTest {
    @Test
    fun supersededCompletionCannotPublishOrClearNewOwner() =
        runBlocking {
            val slot = LoadSlot()
            val events = mutableListOf<String>()
            val first = CompletableDeferred<String>()
            val second = CompletableDeferred<String>()

            fun start(value: CompletableDeferred<String>) =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    slot.run(value::await, { events += "finish" }, replace = true) { events += it }
                }
            val old = start(first)
            val current = start(second)
            first.complete("old")
            old.join()
            assertEquals(emptyList<String>(), events)
            second.complete("current")
            current.join()
            assertEquals(listOf("current", "finish"), events)
        }

    @Test
    fun cancelledOwnerCanBeReplacedBeforeItsTransportReturns() =
        runBlocking {
            val slot = LoadSlot()
            val events = mutableListOf<String>()
            val release = CompletableDeferred<Unit>()
            val newer = CompletableDeferred<String>()
            val old =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    slot.run(
                        fetch = {
                            withContext(NonCancellable) { release.await() }
                            "cancelled"
                        },
                        finish = { events += "old finish" },
                    ) { events += it }
                }
            old.cancel()
            val current =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    slot.run(newer::await, { events += "finish" }) { events += it }
                }
            slot.run({ error("duplicate fetch") }, { error("duplicate release") }) { error("duplicate commit") }
            release.complete(Unit)
            old.join()
            assertEquals(true, old.isCancelled)
            assertEquals(emptyList<String>(), events)
            newer.complete("current")
            current.join()
            assertEquals(listOf("current", "finish"), events)
        }

    @Test
    fun pageFailureIsIndependentOfContinuation() {
        val pages = PageState()
        assertEquals(false, pages.loaded)
        assertEquals(1, pages.retryOrNext())
        pages.onSuccess(3)
        assertEquals(3, pages.loadMorePage())
        pages.onFailure(1)
        assertEquals(1, pages.retryOrNext())
        assertNull(pages.loadMorePage())
        assertEquals(3, pages.nextPage)
        pages.onSuccess(null)
        assertEquals(true, pages.loaded)
        assertNull(pages.failedPage)
        assertNull(pages.retryOrNext())
        pages.onFailure(1)
        assertEquals(1, pages.retryOrNext())
        pages.reset()
        assertEquals(false, pages.loaded)
        assertNull(pages.failedPage)
    }
}
