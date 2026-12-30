package com.weiboreopen.core

import androidx.compose.runtime.Immutable
import com.weiboreopen.core.engine.ContentFilterEngine
import com.weiboreopen.core.engine.FeedReadAnchor
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.ReverseTimelineEngine
import com.weiboreopen.core.engine.ReverseTimelineState
import com.weiboreopen.core.engine.TimelineEntry
import com.weiboreopen.core.engine.TimelineGap
import com.weiboreopen.core.engine.canonicalStatusId
import com.weiboreopen.core.engine.compareIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection.HTTP_OK

@Immutable
sealed interface WeiboResult<out T> {
    data class Success<T>(
        val value: T,
    ) : WeiboResult<T>

    data class Failure(
        val result: ApiResult,
    ) : WeiboResult<Nothing>
}

@Immutable
data class RepositoryFeed(
    val entries: List<TimelineEntry>,
    val preferences: FeedPreferences,
    val anchor: FeedReadAnchor?,
    val anchorIndex: Int?,
    val nextCursor: String?,
    val adBlockedCount: Int,
    val ruleBlockedCount: Int,
)

interface WeiboTimeline {
    fun observeFeed(feedKey: String): Flow<RepositoryFeed>

    suspend fun refresh(
        feedKey: String,
        group: FeedGroup? = null,
    ): WeiboResult<FeedPage>

    suspend fun peekLatestPage(group: FeedGroup? = null): WeiboResult<FeedPage>

    suspend fun applyRefreshPage(
        feedKey: String,
        page: FeedPage,
        group: FeedGroup? = null,
    ): WeiboResult<FeedPage>

    suspend fun loadMore(
        feedKey: String,
        group: FeedGroup? = null,
    ): WeiboResult<FeedPage>

    suspend fun fillGap(
        feedKey: String,
        gapId: String,
        group: FeedGroup? = null,
    ): WeiboResult<FeedPage>

    suspend fun setFeedPreferences(
        feedKey: String,
        preferences: FeedPreferences,
    )

    suspend fun saveReadAnchor(anchor: FeedReadAnchor)

    fun hide(statusId: String)

    fun undoHide(statusId: String)
}

private data class FeedContent(
    val timeline: ReverseTimelineState,
    val preferences: FeedPreferences,
    val rules: List<MuteRule>,
    val hidden: Set<String>,
    val overlays: Map<InteractionKey, Boolean>,
    val loading: Set<String>,
) {
    fun render(engine: ReverseTimelineEngine): RepositoryFeed {
        val posts = if (overlays.isEmpty()) timeline.posts else timeline.posts.map { overlays.applyTo(it) }
        val filtered =
            ContentFilterEngine.filterFeed(
                posts,
                rules,
                hidden,
                preferences.filterAds,
            )
        val gaps =
            if (loading.isEmpty() || timeline.gaps.isEmpty()) {
                timeline.gaps
            } else {
                timeline.gaps.map { it.copy(isLoading = it.gapId in loading) }
            }
        return RepositoryFeed(
            entries = engine.buildDisplayList(filtered.visiblePosts, gaps, preferences.sortOrder),
            preferences = preferences,
            anchor = null,
            anchorIndex = null,
            nextCursor = timeline.nextCursor,
            adBlockedCount = filtered.adBlockedCount,
            ruleBlockedCount = filtered.ruleBlockedCount,
        )
    }
}

internal class TimelineRepository(
    private val api: WeiboAjaxClient,
    private val payloads: WeiboPayloads,
    private val cache: TimelineCache,
    private val rules: Flow<List<MuteRule>>,
    private val interactions: PostInteractions,
    private val rememberEmojis: suspend (kotlinx.serialization.json.JsonElement) -> Unit = {},
    private val batchPolicy: TimelineBatchPolicy = TimelineBatchPolicy(),
) : WeiboTimeline {
    private val feedRequests = Mutex()
    private val hidden = MutableStateFlow(emptySet<String>())
    private val loadingGaps = MutableStateFlow(emptySet<String>())

    override fun observeFeed(feedKey: String): Flow<RepositoryFeed> =
        flow {
            // Keep one projection per collector. Room reuses the timeline when only the anchor changes.
            val engine = ReverseTimelineEngine(feedKey)
            var previous: FeedContent? = null
            var rendered: RepositoryFeed? = null
            var anchorLookup: Map<String, Int> = emptyMap()
            emitAll(
                combine(
                    cache.observe(feedKey),
                    rules,
                    hidden,
                    interactions.optimistic,
                    loadingGaps,
                ) { snapshot, rules, hidden, overlays, loading ->
                    val content = FeedContent(snapshot.timeline, snapshot.preferences, rules, hidden, overlays, loading)
                    val feed =
                        rendered?.takeIf { content == previous } ?: content.render(engine).also { built ->
                            val lookup = HashMap<String, Int>(built.entries.size)
                            built.entries.forEachIndexed { idx, entry ->
                                if (entry is TimelineEntry.Post) {
                                    lookup.putIfAbsent(canonicalStatusId(entry.status.id), idx)
                                }
                            }
                            anchorLookup = lookup
                        }
                    previous = content
                    rendered = feed
                    val anchorIndex =
                        snapshot.anchor
                            ?.takeIf { it.feedKey == feedKey }
                            ?.let { anchorLookup[canonicalStatusId(it.anchorStatusId)] }
                    feed.copy(
                        anchor = snapshot.anchor,
                        anchorIndex = anchorIndex,
                    )
                },
            )
        }.flowOn(Dispatchers.Default)

    override suspend fun refresh(
        feedKey: String,
        group: FeedGroup?,
    ): WeiboResult<FeedPage> =
        withContext(Dispatchers.IO) {
            feedRequests.withLock {
                refreshBatch(feedKey, group, fetch(group, null))
            }
        }

    override suspend fun peekLatestPage(group: FeedGroup?): WeiboResult<FeedPage> =
        withContext(Dispatchers.IO) {
            feedRequests.withLock { fetch(group, null) }
        }

    override suspend fun applyRefreshPage(
        feedKey: String,
        page: FeedPage,
        group: FeedGroup?,
    ): WeiboResult<FeedPage> =
        withContext(Dispatchers.IO) {
            feedRequests.withLock { refreshBatch(feedKey, group, WeiboResult.Success(page)) }
        }

    private suspend fun refreshBatch(
        feedKey: String,
        group: FeedGroup?,
        first: WeiboResult<FeedPage>,
    ): WeiboResult<FeedPage> {
        if (first is WeiboResult.Failure) return first
        val cached = cache.read(feedKey).timeline.posts
        val boundary = cached.maxWithOrNull { a, b -> compareIds(a.id, b.id) }?.id
        val result =
            if (boundary == null) {
                first
            } else {
                batchPolicy.collect(cached, boundary, null, first) { fetch(group, it) }
            }
        if (result is WeiboResult.Success) commitRefreshPage(feedKey, result.value)
        return result
    }

    private suspend fun commitRefreshPage(
        feedKey: String,
        page: FeedPage,
    ) {
        cache.update(feedKey) { snapshot ->
            val old = snapshot.timeline
            val fresh =
                ReverseTimelineEngine(
                    feedKey,
                ).mergeRefreshPage(old.posts, old.gaps, page.posts, page.nextCursor)
            val oldest = old.posts.map(Status::id).minWithOrNull(::compareIds)
            val extendsTail =
                !snapshot.paginationInitialized ||
                    oldest == null ||
                    page.posts.any { compareIds(it.id, oldest) < 0 }
            snapshot.copy(
                timeline =
                    fresh.copy(
                        nextCursor = if (extendsTail) page.nextCursor else old.nextCursor,
                    ),
                paginationInitialized = true,
            )
        }
    }

    override suspend fun loadMore(
        feedKey: String,
        group: FeedGroup?,
    ): WeiboResult<FeedPage> =
        withContext(Dispatchers.IO) {
            feedRequests.withLock {
                val current = cache.read(feedKey)
                val cursor = current.timeline.nextCursor
                if (cursor == null && current.paginationInitialized) return@withLock emptyFeed
                val result = fetch(group, cursor)
                if (result is WeiboResult.Success) {
                    val requested = cursor.normalizedCursor()?.cursorKey()
                    val candidate = result.value.nextCursor.normalizedCursor()
                    val next = candidate?.takeUnless { it.cursorKey() == requested }
                    val page = result.value.copy(nextCursor = next)
                    cache.update(feedKey) { snapshot ->
                        val old = snapshot.timeline
                        snapshot.copy(
                            timeline =
                                old.copy(
                                    posts = (page.posts + old.posts).distinctBy(Status::id),
                                    nextCursor = page.nextCursor,
                                ),
                            paginationInitialized = true,
                        )
                    }
                    WeiboResult.Success(page)
                } else {
                    result
                }
            }
        }

    override suspend fun fillGap(
        feedKey: String,
        gapId: String,
        group: FeedGroup?,
    ): WeiboResult<FeedPage> =
        withContext(Dispatchers.IO) {
            feedRequests.withLock {
                val timeline = cache.read(feedKey).timeline
                val gap = timeline.gaps.firstOrNull { it.gapId == gapId } ?: return@withLock emptyFeed
                loadingGaps.update { it + gapId }
                try {
                    fillBatch(timeline.posts, gap, group)
                } finally {
                    loadingGaps.update { it - gapId }
                }
            }
        }

    private suspend fun fillBatch(
        cached: List<Status>,
        gap: TimelineGap,
        group: FeedGroup?,
    ): WeiboResult<FeedPage> {
        val cursor = gap.nextCursor ?: gap.upperStatusId
        val result =
            batchPolicy.collect(cached, gap.lowerStatusId, cursor, fetch(group, cursor)) { fetch(group, it) }
        if (result is WeiboResult.Success) {
            cache.update(gap.feedKey) { snapshot ->
                val page = result.value
                val merged =
                    ReverseTimelineEngine(gap.feedKey)
                        .mergeGapFillPage(snapshot.timeline, gap.gapId, page.posts, page.nextCursor)
                snapshot.copy(timeline = merged)
            }
        }
        return result
    }

    override suspend fun setFeedPreferences(
        feedKey: String,
        preferences: FeedPreferences,
    ) = cache.update(feedKey) { it.copy(preferences = preferences) }

    override suspend fun saveReadAnchor(anchor: FeedReadAnchor) = cache.saveAnchor(anchor)

    override fun hide(statusId: String) = hidden.update { it + statusId }

    override fun undoHide(statusId: String) = hidden.update { it - statusId }

    private suspend fun fetch(
        group: FeedGroup?,
        cursor: String?,
    ): WeiboResult<FeedPage> {
        val result = if (group == null) api.friends(maxId = cursor) else api.groupTimeline(group, cursor)
        if (result is ApiResult.Success) rememberEmojis(result.payload)
        return result.parse(payloads::feed)
    }

    private companion object {
        val emptyFeed = WeiboResult.Success(FeedPage(emptyList(), null))
    }
}

internal suspend fun <T> ApiResult.parse(transform: (kotlinx.serialization.json.JsonElement) -> T): WeiboResult<T> =
    when (this) {
        is ApiResult.Success ->
            kotlinx.coroutines.withContext(
                Dispatchers.Default,
            ) { WeiboResult.Success(transform(payload)) }
        else -> WeiboResult.Failure(this)
    }

internal fun unrecognizedResponse(): WeiboResult.Failure =
    WeiboResult.Failure(ApiResult.Failure(HTTP_OK, 0, "响应缺少所需数据", FailureStage.Schema))
