package com.weiboreopen.core.engine

import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.Author
import com.weiboreopen.core.PostDetails
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.Status
import com.weiboreopen.core.TimelineContentFilter
import com.weiboreopen.core.mediaUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Property-based & executable invariant verification suite for :core engines.
 * Every test uses a deterministic seed so failures are 100% reproducible.
 */
class CoreInvariantsPropertyTest {
    @Test
    fun compareIdsFormsStrictTotalOrder() {
        val rng = Random(20261208)
        val sampleIds = List(40) { i -> if (i % 4 == 0) "legacy_$i" else (10_000L + rng.nextLong(500)).toString() }
        for (a in sampleIds) {
            assertEquals(0, compareIds(a, a))
            for (b in sampleIds) {
                assertEquals(-compareIds(b, a).coerceIn(-1, 1), compareIds(a, b).coerceIn(-1, 1))
            }
        }
    }

    @Test
    fun reverseTimelineEnginePreservesUniquenessOrderingGapAndAnchorInvariants() {
        val rng = Random(20261209)
        val engine = ReverseTimelineEngine("home")
        repeat(200) { trial ->
            val finalState = runTimelineTrial(engine, rng, trial)
            finalState.gaps.firstOrNull()?.let { gap ->
                val savedCursor = finalState.nextCursor
                val filled = engine.mergeGapFillPage(finalState, gap.gapId, listOf(status(gap.lowerStatusId)), "next")
                assertFalse("Filled gap ${gap.gapId} should collapse", filled.gaps.any { it.gapId == gap.gapId })
                assertEquals("Main nextCursor must survive gap fill", savedCursor, filled.nextCursor)
            }
        }
    }

    @Test
    fun contentFilterEnginePreservesIdempotenceMonotonicityAndPartitionInvariants() {
        val rng = Random(20261210)
        val keywords = listOf("抽奖", "剧透", "科技", "猫", "日常")
        repeat(300) { trial ->
            val posts = randomPosts(rng, trial, keywords)
            val rules = randomRules(rng, keywords)
            val filterAds = rng.nextBoolean()
            val hideRecent = rng.nextBoolean()
            val filter = TimelineContentFilter.entries[rng.nextInt(TimelineContentFilter.entries.size)]

            val first = ContentFilterEngine.filterFeed(posts, rules, emptySet(), filterAds, filter, hideRecent)
            val second = ContentFilterEngine.filterFeed(posts, rules, emptySet(), filterAds, filter, hideRecent)
            assertEquals(first, second)
            assertEquals(posts.size, first.visiblePosts.size + first.adBlockedCount + first.ruleBlockedCount)

            val enabledOnly = rules.filter { it.enabled }
            val activeIds =
                ContentFilterEngine
                    .filterFeed(posts, enabledOnly, emptySet(), filterAds, filter, hideRecent)
                    .visiblePosts
                    .map { it.id }
            assertEquals(first.visiblePosts.map { it.id }, activeIds)

            val extra = MuteRule("extra", MuteRuleType.KEYWORD, keywords[rng.nextInt(keywords.size)], enabled = true)
            val stricter =
                ContentFilterEngine.filterFeed(
                    posts,
                    rules + extra,
                    emptySet(),
                    filterAds,
                    filter,
                    hideRecent,
                )
            assertTrue(first.visiblePosts.map { it.id }.containsAll(stricter.visiblePosts.map { it.id }))
            if (filterAds) assertTrue(first.visiblePosts.none { it.details.ads.isAd })
        }
    }

    @Test
    fun mediaUrlNormalizationPreservesHttpsIdempotenceAndHostAllowlist() {
        val rng = Random(20261211)
        val allowedHosts =
            listOf("weibo.com", "m.weibo.com", "wx1.sinaimg.cn", "f.video.weibocdn.com", "face.t.sinajs.cn")
        val disallowedHosts = listOf("evil.example.com", "sinaimg.cn.attacker.org", "192.168.1.5", "notweibo.com")
        val schemes = listOf("http://", "https://", "//")

        repeat(250) { i ->
            val host = allowedHosts[rng.nextInt(allowedHosts.size)]
            val scheme = schemes[rng.nextInt(schemes.size)]
            val raw = "$scheme$host/large/pic_$i.jpg?k=${rng.nextInt(999)}"
            val normalized = mediaUrl(raw)
            assertNotNull("Allowed media URL must normalize: $raw", normalized)
            assertTrue("Must upgrade to https: $normalized", normalized!!.startsWith("https://"))
            assertEquals("Normalization must be idempotent", normalized, mediaUrl(normalized))
        }
        for (badHost in disallowedHosts) {
            assertNull("Foreign host must be rejected: $badHost", mediaUrl("https://$badHost/img.jpg"))
        }
        assertNull("Credentialed userinfo URL must be rejected", mediaUrl("https://user:pass@wx1.sinaimg.cn/a.jpg"))
    }

    private fun runTimelineTrial(
        engine: ReverseTimelineEngine,
        rng: Random,
        trial: Int,
    ): ReverseTimelineState {
        var state = ReverseTimelineState()
        var baseId = 1_000L
        repeat(5) { step ->
            val disjoint = rng.nextBoolean()
            val batchSize = rng.nextInt(1, 7)
            val startId =
                if (disjoint) {
                    baseId +
                        rng.nextLong(
                            20,
                            40,
                        )
                } else {
                    (baseId - rng.nextLong(0, 4)).coerceAtLeast(1L)
                }
            val incoming = List(batchSize) { offset -> status(id = (startId + offset).toString()) }
            baseId = maxOf(baseId, startId + batchSize)

            val prevIds = state.posts.map { it.id }.toSet()
            val newestCached = state.posts.maxByOrNull { it.id.toLong() }?.id
            val oldestIncoming = incoming.minByOrNull { it.id.toLong() }?.id
            state = engine.mergeRefreshPage(state.posts, state.gaps, incoming, incomingNextCursor = "cur-$trial-$step")
            assertTimelineStepInvariants(engine, state, prevIds, newestCached, oldestIncoming, rng)
        }
        return state
    }

    @Suppress("LongParameterList") // Bundles step-level invariant expectations for one refresh transition.
    private fun assertTimelineStepInvariants(
        engine: ReverseTimelineEngine,
        state: ReverseTimelineState,
        prevIds: Set<String>,
        newestCached: String?,
        oldestIncoming: String?,
        rng: Random,
    ) {
        val postIds = state.posts.map { it.id }
        assertEquals(postIds.size, postIds.toSet().size)
        assertTrue(postIds.toSet().containsAll(prevIds))
        for (i in 0 until state.posts.lastIndex) {
            assertTrue(compareIds(state.posts[i].id, state.posts[i + 1].id) > 0)
        }
        val disjointNewer =
            oldestIncoming != null && newestCached != null && compareIds(oldestIncoming, newestCached) > 0
        if (disjointNewer) {
            assertTrue(state.gaps.any { it.upperStatusId == oldestIncoming && it.lowerStatusId == newestCached })
        }
        for (order in FeedSortOrder.entries) {
            val display = engine.buildDisplayList(state.posts, state.gaps, order)
            val displayPostIds = display.filterIsInstance<TimelineEntry.Post>().map { it.status.id }
            val expectedOrder = if (order == FeedSortOrder.NewestFirst) postIds else postIds.reversed()
            assertEquals(expectedOrder, displayPostIds)
            val pick = postIds[rng.nextInt(postIds.size)]
            val resolved = engine.resolveAnchorIndex(display, FeedReadAnchor("home", pick, 0, 0L))
            assertNotNull(resolved)
            assertEquals(pick, (display[resolved!!] as TimelineEntry.Post).status.id)
        }
    }

    private fun randomPosts(
        rng: Random,
        trial: Int,
        keywords: List<String>,
    ): List<Status> {
        val sources = listOf("iPhone", "Android", "微博网页版", null)
        return List(rng.nextInt(1, 15)) { idx ->
            val isAd = rng.nextInt(5) == 0
            val isRecent = !isAd && rng.nextInt(5) == 0
            val kw = keywords[rng.nextInt(keywords.size)]
            val media =
                buildList {
                    if (rng.nextBoolean()) {
                        add(PostMedia.Picture("https://wx1.sinaimg.cn/bmiddle/$idx.jpg", null, null))
                    }
                    if (rng.nextBoolean()) add(PostMedia.Video(null, emptyList()))
                }
            val repost =
                if (rng.nextInt(4) == 0) {
                    status(id = "r$idx", text = "转发 ${keywords[rng.nextInt(keywords.size)]}")
                } else {
                    null
                }
            status(
                id = "${trial * 100 + idx}",
                author = Author("u${rng.nextInt(5)}", "用户${rng.nextInt(5)}", null),
                text = "测试 #$kw# $kw 内容 $idx",
                source = sources[rng.nextInt(sources.size)],
                ads = AdSignals(isAd, null, null, if (isRecent) "最近赞过" else null, false, false),
                media = media,
                repost = repost,
            )
        }
    }

    private fun randomRules(
        rng: Random,
        keywords: List<String>,
    ): List<MuteRule> =
        List(rng.nextInt(0, 6)) { rIdx ->
            val type = MuteRuleType.entries[rng.nextInt(MuteRuleType.entries.size)]
            val pattern =
                when (type) {
                    MuteRuleType.KEYWORD, MuteRuleType.TOPIC -> keywords[rng.nextInt(keywords.size)]
                    MuteRuleType.USER_ID, MuteRuleType.BLOCKED_USER -> "u${rng.nextInt(5)}"
                    MuteRuleType.USER_NAME -> "用户${rng.nextInt(5)}"
                    MuteRuleType.SOURCE -> "iPhone"
                }
            MuteRule("r$rIdx", type, pattern, enabled = rng.nextBoolean())
        }

    @Suppress("LongParameterList") // Test factory for synthetic statuses with optional fields.
    private fun status(
        id: String,
        author: Author = Author("u1", "作者", null),
        text: String = "正文 $id",
        source: String? = null,
        ads: AdSignals = AdSignals(false, null, null, null, false, false),
        media: List<PostMedia> = emptyList(),
        repost: Status? = null,
    ): Status =
        Status(
            id = id,
            mblogId = "m$id",
            author = author,
            text = text,
            createdAt = null,
            details = PostDetails(isLongText = false, ads = ads, favorited = false, liked = false),
            media = media,
            repost = repost,
            sourceLabel = source,
        )
}
