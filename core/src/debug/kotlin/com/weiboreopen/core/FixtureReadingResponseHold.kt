package com.weiboreopen.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class FixtureReadingResponseHold(
    private val emit: (String) -> Unit,
) {
    @Volatile
    var timeOrderEnabled = false

    private val armed = AtomicBoolean(false)
    private val active = AtomicReference<CompletableDeferred<Unit>?>(null)

    fun configure(kind: String?) {
        armed.set(kind == "reading-older-held")
        active.getAndSet(null)?.cancel()
        if (kind == "reading-older-held") emit("reading_older_hold=armed")
    }

    suspend fun awaitResponse(
        path: String,
        query: String,
    ): Boolean {
        if (!timeOrderEnabled || !armed.get() || path != "/ajax/$FRIENDS_TIMELINE") return true
        val params = parameters(query)
        val matching = params["max_id"] == "8701" && params["list_id"] == null
        val cursorKind =
            when (params["max_id"]) {
                "8701" -> "expected"
                null -> "first"
                else -> "other"
            }
        emit("reading_older_read=$cursorKind target=$matching")
        return if (matching && armed.compareAndSet(true, false)) hold() else true
    }

    private suspend fun hold(): Boolean {
        val release = CompletableDeferred<Unit>()
        active.set(release)
        emit("reading_older_hold=started")
        val completed =
            try {
                withTimeoutOrNull(HOLD_TIMEOUT_MS) {
                    release.await()
                    true
                } == true
            } finally {
                active.compareAndSet(release, null)
            }
        val phase = if (completed) "released" else "timeout"
        emit("reading_older_hold=$phase")
        return completed
    }

    fun release(): Boolean = timeOrderEnabled && active.get()?.complete(Unit) == true

    private companion object {
        const val HOLD_TIMEOUT_MS = 12_000L
    }
}
