package com.weiboreopen.core

import com.weiboreopen.core.engine.ContentFilterEngine
import com.weiboreopen.core.engine.FeedReadAnchor
import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleType
import com.weiboreopen.core.engine.ReverseTimelineEngine
import com.weiboreopen.core.engine.TimelineEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic pipeline benchmark + exact output fingerprint test.
 * Measures wall-clock latency, throughput, allocated bytes, server request counts, and success rate
 * on sanitized Golden Fixtures so pre/post optimization numbers are directly comparable.
 */
class PipelineBenchmarkTest {
    private val origin = "http://127.0.0.1:8080"
    private val payloads = WeiboPayloads(origin)

    @Test
    fun `benchmark core pipeline workloads and verify deterministic fingerprints`() =
        runBlocking {
            val loopback = measureLoopbackFiveStep(loadEmojiMap(), buildRealisticMuteRules(MUTE_RULE_COUNT))
            val allReports = runComputeBenchmarks() + loopback
            println(formatBanner(allReports))
            assertTrue(allReports.all { it.totalMs >= 0.0 })
        }

    private suspend fun runComputeBenchmarks(): List<BenchResult> {
        val timelineJson = buildSyntheticTimelineJson(STATUS_BATCH_SIZE)
        val preParsedTimeline = WeiboJson.parseToJsonElement(timelineJson)
        val parsedFeed = payloads.feed(preParsedTimeline)
        assertEquals(STATUS_BATCH_SIZE, parsedFeed.posts.size)
        assertEquals(syntheticIds(STATUS_BATCH_SIZE), parsedFeed.posts.map { it.id })
        assertTrue(parsedFeed.posts.all { "测试正文" in it.text })
        val emojiMap = loadEmojiMap()
        assertTrue(emojiMap.isNotEmpty())
        val searchHtml = buildSyntheticSearchHtml(SEARCH_CARD_COUNT)
        val searchDoc = Jsoup.parse(searchHtml)
        val fixedNow = Instant.parse("2026-12-19T12:00:00Z")
        return listOf(
            measure("feed_json_plus_parse_120", WARMUP_ITERS, BENCH_ITERS) {
                feedFingerprint(payloads.feed(WeiboJson.parseToJsonElement(timelineJson)))
            },
            measure("feed_parse_only_120", WARMUP_ITERS, BENCH_ITERS) {
                feedFingerprint(payloads.feed(preParsedTimeline))
            },
            measureComments(),
            measureRichText(parsedFeed.posts, emojiMap),
            measureLongUrl(),
            measureFilter("filter_feed_120x60", parsedFeed.posts, MUTE_RULE_COUNT, FILTER_BENCH_ITERS),
            measureFilter("filter_feed_120x600", parsedFeed.posts, LARGE_MUTE_RULE_COUNT, BENCH_ITERS),
            measureReverse(parsedFeed.posts),
            measure("search_html_doc_40", WARMUP_ITERS, BENCH_ITERS) {
                searchFingerprint(SearchHtmlParser.parse(searchDoc, 1, fixedNow))
            },
            measure("search_html_full_40", WARMUP_ITERS, BENCH_ITERS) {
                searchFingerprint(SearchHtmlParser.parse(Jsoup.parse(searchHtml), 1, fixedNow))
            },
        )
    }

    private fun syntheticIds(count: Int) = List(count) { (BASE_SYNTHETIC_ID - it).toString() }

    private fun searchFingerprint(result: JsonObject?): String {
        val cards = requireNotNull(result).getValue("statuses").jsonArray
        val ids = cards.map { card -> card.jsonObject.getValue("idstr") }
        assertEquals(syntheticIds(SEARCH_CARD_COUNT), ids.map { it.jsonPrimitive.content })
        return result.toString()
    }

    private fun loadEmojiMap(): Map<String, Emoji> =
        payloads.emojis(WeiboJson.parseToJsonElement(readFixtureText("emoji.json")))

    private fun measureComments(): BenchResult {
        val commentPayloads =
            listOf("comments-paginated.json", "comments-body-fidelity.json", "replies.json").map(::readFixtureText)
        return measure("comment_parse_batch", WARMUP_ITERS, BENCH_ITERS) {
            val sb = StringBuilder()
            repeat(COMMENT_REPEAT) {
                val p1 = payloads.comments(WeiboJson.parseToJsonElement(commentPayloads[0]))
                val p2 = payloads.comments(WeiboJson.parseToJsonElement(commentPayloads[1]))
                val p3 = payloads.replies(WeiboJson.parseToJsonElement(commentPayloads[2]))
                if (it == 0) {
                    assertEquals((8501..8522).map(Int::toString), p1.comments.map { it.id })
                    assertEquals("301", p2.comments.single().id)
                    assertEquals("401", p3.comments.single().id)
                    sb.append(commentsFingerprint(p1)).append('|')
                    sb.append(commentsFingerprint(p2)).append('|').append(commentsFingerprint(p3))
                }
            }
            sb.toString()
        }
    }

    private suspend fun measureRichText(
        posts: List<Status>,
        emojiMap: Map<String, Emoji>,
    ): BenchResult =
        measure("richtext_precompute_120", WARMUP_ITERS, BENCH_ITERS) {
            val sb = StringBuilder()
            for (post in posts) {
                val spans = RichText.parse(post.displayText, emojiMap, post.textIsRaw)
                assertTrue(spans.any { it is TextSpan.Accent })
                for (span in spans) {
                    when (span) {
                        is TextSpan.Plain -> sb.append('P').append(span.text.length)
                        is TextSpan.Accent -> sb.append('A').append(span.text).append(span.target.orEmpty())
                        is TextSpan.InlineEmoji -> sb.append('E').append(span.text).append(span.url)
                    }
                }
            }
            sb.toString()
        }

    private fun measureLongUrl(): BenchResult {
        val longUrlText = "see https://weibo.com/test?q=" + "a".repeat(LONG_URL_LEN) + ")".repeat(LONG_URL_PARENS)
        return measure("richtext_long_url_trim_2k", WARMUP_ITERS, BENCH_ITERS) {
            val links = RichText.linksIn(longUrlText)
            assertEquals(longUrlText.removePrefix("see ").trimEnd(')'), links.single().second)
            "${links.size}|${links.firstOrNull()?.second?.length ?: 0}"
        }
    }

    private fun measureFilter(
        name: String,
        posts: List<Status>,
        ruleCount: Int,
        iters: Int,
    ): BenchResult {
        val rules = buildRealisticMuteRules(ruleCount)
        // The first of the 22 cycling templates is an ad. Topic 3 is muted in both rule sets.
        val expected =
            syntheticIds(STATUS_BATCH_SIZE).filterIndexed { index, _ ->
                index % TEMPLATE_COUNT != 0 && index % TOPIC_BUCKETS != TOPIC_MATCH_RULE_IDX
            }
        return measure(name, WARMUP_ITERS, iters) {
            val result = ContentFilterEngine.filterFeed(posts, rules)
            assertEquals(expected, result.visiblePosts.map { it.id })
            assertEquals(6, result.adBlockedCount)
            assertEquals(12, result.ruleBlockedCount)
            "${result.visiblePosts.size}|${result.adBlockedCount}|${result.ruleBlockedCount}|" +
                result.visiblePosts.joinToString(",") { it.id }
        }
    }

    private fun measureReverse(seedPosts: List<Status>): BenchResult {
        val largePosts = buildLargePostList(seedPosts, LARGE_TIMELINE_SIZE)
        val incomingSlice = largePosts.take(INCOMING_REFRESH_SIZE)
        val reverseAnchor = FeedReadAnchor("friends", largePosts[LARGE_TIMELINE_SIZE / 2].id, 19, 123L)
        val engine = ReverseTimelineEngine("friends")
        return measure("reverse_merge_display_5k", WARMUP_ITERS, BENCH_ITERS) {
            val merged = engine.mergeRefreshPage(largePosts, emptyList(), incomingSlice, null)
            val display = engine.buildDisplayList(merged.posts, merged.gaps, FeedSortOrder.OldestFirst)
            val anchorIdx = engine.resolveAnchorIndex(display, reverseAnchor)
            assertEquals(LARGE_TIMELINE_SIZE, merged.posts.size)
            assertEquals(LARGE_TIMELINE_SIZE, display.size)
            assertEquals(LARGE_TIMELINE_SIZE / 2 - 1, anchorIdx)
            "${merged.posts.size}|${display.size}|$anchorIdx"
        }
    }

    private fun formatBanner(allReports: List<BenchResult>): String =
        buildString {
            appendLine("=== PIPELINE_BENCHMARK_SUMMARY ===")
            appendLine("workload | iters | total_ms | avg_ms | alloc_kb_per_iter | fingerprint")
            for (r in allReports) {
                val allocation = r.allocKbPerIter?.let { "%.1f".format(it) } ?: "N/A"
                appendLine(
                    "${r.name} | ${r.iterations} | ${"%.2f".format(r.totalMs)} | " +
                        "${"%.4f".format(r.avgMs)} | $allocation | ${r.fingerprint}",
                )
            }
            appendLine("=== END_PIPELINE_BENCHMARK_SUMMARY ===")
        }

    private suspend fun measureLoopbackFiveStep(
        emojiMap: Map<String, Emoji>,
        rules: List<MuteRule>,
    ): BenchResult {
        var totalServerRequests = 0
        var totalSuccesses = 0
        var lastStateFingerprint = ""
        val allocBefore = currentThreadAllocatedBytes()
        val start = System.nanoTime()
        repeat(LOOPBACK_ITERS) {
            val (reqs, ok, fp) = runOneFiveStepReplay(emojiMap, rules)
            totalServerRequests += reqs
            totalSuccesses += ok
            if (lastStateFingerprint.isNotEmpty()) assertEquals(lastStateFingerprint, fp)
            lastStateFingerprint = fp
        }
        val elapsedNs = System.nanoTime() - start
        val allocBytes = allocatedSince(allocBefore)
        assertEquals(LOOPBACK_ITERS * FOUR_OPERATIONS, totalSuccesses)
        assertEquals(LOOPBACK_ITERS * FIVE_STEPS, totalServerRequests)
        return BenchResult(
            name = "loopback_5step_replay(req=$totalServerRequests,operations=$totalSuccesses)",
            iterations = LOOPBACK_ITERS,
            totalMs = elapsedNs / NANOS_PER_MS,
            avgMs = (elapsedNs / NANOS_PER_MS) / LOOPBACK_ITERS,
            allocKbPerIter = allocBytes?.let { it / BYTES_PER_KB / LOOPBACK_ITERS },
            fingerprint = sha256Short(lastStateFingerprint),
        )
    }

    private suspend fun runOneFiveStepReplay(
        emojiMap: Map<String, Emoji>,
        rules: List<MuteRule>,
    ): Triple<Int, Int, String> {
        val serverReqs = AtomicInteger(0)
        val root = File("../fixtures/sanitized")
        return LoopbackFixtureServer(
            onFeedRequest = { serverReqs.incrementAndGet() },
            loadAsset = { path -> root.resolve(path).readBytes() },
        ).use { server ->
            val api = WeiboAjaxClient(server.origin, allowLoopback = true)
            val localPayloads = WeiboPayloads(server.origin)
            val interactions = PostInteractions(api, localPayloads) { _, _, _ -> }
            val repo =
                TimelineRepository(
                    api,
                    localPayloads,
                    InMemoryTimelineCache(),
                    MutableStateFlow(rules),
                    interactions,
                    batchPolicy = TimelineBatchPolicy(paceMs = 0),
                )
            val r1 = repo.refresh("friends")
            val r2 = repo.loadMore("friends")
            val r3 = repo.loadMore("friends")
            repo.setFeedPreferences("friends", FeedPreferences(FeedSortOrder.OldestFirst))
            repo.saveReadAnchor(FeedReadAnchor("friends", "1005", 19, 123L))
            val r4 = repo.refresh("friends")
            val finalFeed = repo.observeFeed("friends").first()
            assertTrue(finalFeed.entries.none { it is TimelineEntry.Gap })
            assertTrue(finalFeed.entries.any { it is TimelineEntry.Post && it.status.id == "1010" })
            val spansTotal =
                finalFeed.entries.filterIsInstance<TimelineEntry.Post>().sumOf { entry ->
                    RichText.parse(entry.status.displayText, emojiMap, entry.status.textIsRaw).size
                }
            val ok =
                listOf(r1, r2, r3, r4).count { it is WeiboResult.Success && it.value.continuationFailure == null }
            val postIds = finalFeed.entries.filterIsInstance<TimelineEntry.Post>().joinToString(",") { it.status.id }
            val fp =
                "${finalFeed.entries.size}|${finalFeed.adBlockedCount}|${finalFeed.anchorIndex}|$spansTotal|$postIds"
            Triple(serverReqs.get(), ok, fp)
        }
    }

    private fun feedFingerprint(page: FeedPage): String =
        buildString {
            assertEquals(syntheticIds(STATUS_BATCH_SIZE), page.posts.map { it.id })
            append(page.posts.size).append('|').append(page.visiblePosts.size).append('|')
            append(page.nextCursor).append('|').append(page.nextPage).append('|')
            for (p in page.posts) {
                append(p.id)
                    .append(':')
                    .append(p.mblogId)
                    .append(':')
                    .append(p.text)
                    .append(':')
                append(p.displayText).append(':').append(p.media.size).append(':')
                append(p.pictureLinks.size).append(':').append(p.urlCards.size).append(':')
                append(p.article?.url.orEmpty()).append(':').append(p.linkPreview?.url.orEmpty()).append(':')
                append(p.repost?.id.orEmpty()).append(';')
            }
        }

    private fun commentsFingerprint(page: CommentPage): String =
        buildString {
            append(page.comments.size).append(':').append(page.nextCursor).append('|')
            for (c in page.comments) {
                append(c.id)
                    .append(':')
                    .append(c.text)
                    .append(':')
                    .append(c.pictureUrls.joinToString(","))
                append(':').append(c.replies.size).append(';')
            }
        }

    private fun buildLargePostList(
        seed: List<Status>,
        total: Int,
    ): List<Status> =
        (0 until total).map { idx ->
            val base = seed[idx % seed.size]
            val id = (LARGE_BASE_ID - idx).toString()
            base.copy(id = id, mblogId = "L$id")
        }

    private inline fun measure(
        name: String,
        warmup: Int,
        iterations: Int,
        block: () -> String,
    ): BenchResult {
        require(warmup > 0)
        val lastSummary = block()
        assertTrue(name, lastSummary.isNotBlank())
        repeat(warmup - 1) { assertEquals(lastSummary, block()) }
        val allocBefore = currentThreadAllocatedBytes()
        val start = System.nanoTime()
        repeat(iterations) {
            val summary = block()
            assertEquals(lastSummary, summary)
        }
        val elapsedNs = System.nanoTime() - start
        val allocBytes = allocatedSince(allocBefore)
        return BenchResult(
            name = name,
            iterations = iterations,
            totalMs = elapsedNs / NANOS_PER_MS,
            avgMs = (elapsedNs / NANOS_PER_MS) / iterations,
            allocKbPerIter = allocBytes?.let { it / BYTES_PER_KB / iterations },
            fingerprint = sha256Short(lastSummary),
        )
    }

    private fun buildSyntheticTimelineJson(count: Int): String {
        val f1 = WeiboJson.parseToJsonElement(readFixtureText("friends-1.json")).jsonObject
        val f2 = WeiboJson.parseToJsonElement(readFixtureText("friends-2.json")).jsonObject
        val visual = WeiboJson.parseToJsonElement(readFixtureText("visual.json")).jsonObject
        val templates =
            listOf(f1, f2, visual).flatMap { doc ->
                val data = (doc["data"] as? JsonObject) ?: doc
                (data["statuses"] as? JsonArray).orEmpty().map { it.jsonObject }
            }
        val baseId = BASE_SYNTHETIC_ID
        val generated =
            (0 until count).map { i ->
                val tpl = templates[i % templates.size]
                val id = (baseId - i).toString()
                val picPid = "0060lm7Tly1h5k8v9abc${i % 10}j30u0140abc"
                val anchorLink =
                    "<a href=\"https://weibo.com/n/用户$i\" usercard=\"name=用户$i\">@用户$i</a> " +
                        "<a href=\"https://t.cn/A6Pic$i\" data-pid=\"$picPid\">查看图片</a>"
                val rawText =
                    "测试正文 $i #话题${i % TOPIC_BUCKETS}# @用户$i [微笑][doge] " +
                        "查看链接 https://t.cn/A6Test$i 附带 $anchorLink"
                val merged = tpl.toMutableMap()
                merged["id"] = JsonPrimitive(baseId - i)
                merged["idstr"] = JsonPrimitive(id)
                merged["mblogid"] = JsonPrimitive("M$id")
                merged["text"] = JsonPrimitive(rawText)
                if (i % 2 == 0) {
                    val rawLine = "测试正文 $i #话题${i % TOPIC_BUCKETS}# @用户$i [微笑][doge] https://t.cn/A6Test$i"
                    merged["text_raw"] = JsonPrimitive(rawLine)
                } else {
                    merged.remove("text_raw")
                }
                JsonObject(merged)
            }
        val wrapped =
            buildJsonObject {
                put("ok", JsonPrimitive(1))
                put(
                    "data",
                    buildJsonObject {
                        put("statuses", JsonArray(generated))
                        put("max_id", JsonPrimitive((baseId - count).toString()))
                    },
                )
            }
        return wrapped.toString()
    }

    private fun buildRealisticMuteRules(count: Int): List<MuteRule> =
        (0 until count).map { idx ->
            val type = MuteRuleType.entries[idx % MuteRuleType.entries.size]
            val pattern =
                when (type) {
                    MuteRuleType.KEYWORD -> "屏蔽关键词_$idx"
                    MuteRuleType.USER_ID -> "999000$idx"
                    MuteRuleType.USER_NAME -> "屏蔽用户_$idx"
                    MuteRuleType.TOPIC -> if (idx == TOPIC_MATCH_RULE_IDX) "#话题3#" else "#冷门话题$idx#"
                    MuteRuleType.SOURCE -> "未知客户端_$idx"
                    MuteRuleType.BLOCKED_USER -> "888000$idx"
                }
            MuteRule("rule-$idx", type, pattern, enabled = true, createdAtMs = idx.toLong())
        }

    private fun buildSyntheticSearchHtml(cardCount: Int): String =
        buildString {
            append("<html><body>")
            repeat(cardCount) { i ->
                val mid = BASE_SYNTHETIC_ID - i
                append(
                    """
                    <div class="card-wrap" action-type="feed_list_item" mid="$mid">
                      <div class="avator"><img src="//tvax1.sinaimg.cn/crop.0.0.100.100/avatar$i.jpg" /></div>
                      <div class="content">
                        <a class="name" href="//weibo.com/u/${100000 + i}" nick-name="作者$i">作者$i</a>
                        <span class="icon-vip-b"></span>
                        <p node-type="feed_list_content">搜索正文 $i <br/> #热搜话题$i# @朋友$i &amp; 详情</p>
                        <div class="media media-piclist">
                          <img src="//wx1.sinaimg.cn/orj360/0060lm7Tly1pic$i.jpg" />
                        </div>
                        <div class="from"><a href="//weibo.com/100/$mid">今天 10:${"%02d".format(
                        i % 60,
                    )}</a><a href="#">微博网页版</a></div>
                      </div>
                      <div class="card-act"><ul><li><a>转发 ${i + 1}</a></li><li><a>评论 ${i + 2}</a></li><li><a>赞 ${i + 3}</a></li></ul></div>
                    </div>
                    """.trimIndent(),
                )
            }
            append("""<a class="next" href="/weibo?q=test&page=2">下一页</a></body></html>""")
        }

    private fun readFixtureText(name: String): String = File("../fixtures/sanitized").resolve(name).readText()

    private fun allocatedSince(before: Long?): Long? {
        if (before == null) return null
        return currentThreadAllocatedBytes()?.minus(before)?.takeIf { it >= 0 }
    }

    // Android's compile classpath lacks the host JDK management interfaces.
    private fun currentThreadAllocatedBytes(): Long? =
        try {
            val factory = Class.forName("java.lang.management.ManagementFactory")
            val bean = factory.getMethod("getThreadMXBean").invoke(null)
            val iface = Class.forName("com.sun.management.ThreadMXBean")
            if (iface.isInstance(bean)) {
                val bytes = iface.getMethod("getCurrentThreadAllocatedBytes").invoke(bean) as? Long
                bytes?.takeIf { it >= 0 }
            } else {
                null
            }
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: SecurityException) {
            null
        }

    private fun sha256Short(text: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(text.toByteArray())
            .take(HASH_PREFIX_BYTES)
            .joinToString("") { "%02x".format(it) }

    private data class BenchResult(
        val name: String,
        val iterations: Int,
        val totalMs: Double,
        val avgMs: Double,
        val allocKbPerIter: Double?,
        val fingerprint: String,
    )

    private companion object {
        const val TEMPLATE_COUNT = 22
        const val STATUS_BATCH_SIZE = 120
        const val MUTE_RULE_COUNT = 60
        const val LARGE_MUTE_RULE_COUNT = 600
        const val LARGE_TIMELINE_SIZE = 5000
        const val INCOMING_REFRESH_SIZE = 20
        const val LONG_URL_LEN = 2048
        const val LONG_URL_PARENS = 1024
        const val SEARCH_CARD_COUNT = 40
        const val WARMUP_ITERS = 8
        const val BENCH_ITERS = 30
        const val FILTER_BENCH_ITERS = 200
        const val LOOPBACK_ITERS = 6
        const val FOUR_OPERATIONS = 4
        const val FIVE_STEPS = 5
        const val COMMENT_REPEAT = 10
        const val TOPIC_BUCKETS = 10
        const val TOPIC_MATCH_RULE_IDX = 3
        const val BASE_SYNTHETIC_ID = 5000000000000000L
        const val LARGE_BASE_ID = 6000000000000000L
        const val NANOS_PER_MS = 1_000_000.0
        const val BYTES_PER_KB = 1024.0
        const val HASH_PREFIX_BYTES = 6
    }
}
