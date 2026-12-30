package com.weiboreopen.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicInteger

internal class InMemoryTimelineCache : TimelineCache {
    private val writeCount = AtomicInteger()
    val writes: Int get() = writeCount.get()

    private val snapshots = MutableStateFlow(emptyMap<String, FeedSnapshot>())

    override fun observe(feedKey: String) = snapshots.map { it[feedKey] ?: FeedSnapshot() }

    override suspend fun read(feedKey: String): FeedSnapshot = snapshots.value[feedKey] ?: FeedSnapshot()

    suspend fun gaps(feedKey: String = "home") = read(feedKey).timeline.gaps

    override suspend fun update(
        feedKey: String,
        transform: (FeedSnapshot) -> FeedSnapshot,
    ) {
        writeCount.incrementAndGet()
        snapshots.update { it + (feedKey to transform(it[feedKey] ?: FeedSnapshot())) }
    }
}
