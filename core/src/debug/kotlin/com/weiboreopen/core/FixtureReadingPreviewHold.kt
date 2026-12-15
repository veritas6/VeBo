package com.weiboreopen.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/** Only the first unknown B/C preview is gated; repeated in-flight reads cannot bypass it. */
internal class FixtureReadingPreviewHold(
    private val emit: (String) -> Unit,
) {
    @Volatile
    var readingBcEnabled = false

    @Volatile
    private var pending: PendingPreview? = null

    fun configure(
        kind: String?,
        trialId: String?,
    ) {
        pending?.gate?.cancel()
        pending =
            ReadingNeighborTrial
                .fromStorageId(trialId)
                ?.takeIf { kind == "reading-neighbor-held" }
                ?.let(::PendingPreview)
    }

    suspend fun awaitResponse(
        path: String,
        query: String,
    ): Boolean {
        val request = matching(path, query) ?: return true
        if (request.started.compareAndSet(false, true)) emit("reading_neighbor_hold=started")
        if (request.trial.id != null) emit("reading_neighbor_hold=waiting trial=${request.trial.id}")
        val allowed = withTimeoutOrNull(HOLD_TIMEOUT_MS) { request.gate.await() }
        if (allowed == null && request.gate.complete(false)) emit("reading_neighbor_hold=timeout")
        if (allowed == true && request.released.compareAndSet(false, true)) emit("reading_neighbor_hold=released")
        return allowed == true
    }

    fun release(query: String): Boolean =
        readingBcEnabled &&
            pending?.let {
                query == it.trial.releaseQuery && it.started.get() && it.gate.complete(true)
            } == true

    fun returned(
        path: String,
        query: String,
        bytes: Int,
    ) {
        if (matching(path, query)?.released?.get() == true) emit("reading_neighbor_response=sent bytes=$bytes")
    }

    private fun matching(
        path: String,
        query: String,
    ): PendingPreview? =
        pending?.takeIf { readingBcEnabled && path == "/media/cover.jpg" && query == it.trial.previewQuery }

    private class PendingPreview(
        val trial: ReadingNeighborTrial,
    ) {
        val gate = CompletableDeferred<Boolean>()
        val started = AtomicBoolean(false)
        val released = AtomicBoolean(false)
    }

    private companion object {
        const val HOLD_TIMEOUT_MS = 45_000L
    }
}
